"""Lamp registry for Lumos, kept in .storage/lumos."""

from __future__ import annotations

import base64
import binascii
import math
import struct
from typing import Any

from homeassistant.core import HomeAssistant
from homeassistant.helpers import device_registry as dr, entity_registry as er
from homeassistant.helpers.dispatcher import async_dispatcher_send
from homeassistant.helpers.storage import Store
from homeassistant.util import dt as dt_util
from homeassistant.util.ulid import ulid_now

from .const import (
    DOMAINS,
    KEEP_ON_PREFIX,
    MAX_DIMS,
    MAX_REFERENCES_PER_LAMP,
    MAX_THUMB_BYTES,
    MIN_DIMS,
    SIGNAL_DEVICE,
    SIGNAL_REGISTRY,
    STATES,
    STORAGE_KEY,
    STORAGE_VERSION,
)


def is_keep_on(name: str | None) -> bool:
    """True for entities that must never be switched (name starts with KAON)."""
    return bool(name) and name.strip().upper().startswith(KEEP_ON_PREFIX)


class LumosError(Exception):
    """A request that the registry refuses. code is sent to the app."""

    def __init__(self, code: str, message: str) -> None:
        super().__init__(message)
        self.code = code


def decode_embedding(value: str) -> int:
    """Check a base64 little-endian float16 vector. Return its dimension."""
    try:
        raw = base64.b64decode(value, validate=True)
    except (binascii.Error, ValueError) as err:
        raise LumosError("invalid_embedding", "Embedding is not valid base64") from err
    if len(raw) % 2:
        raise LumosError("invalid_embedding", "Embedding length must be a multiple of 2 bytes")
    dims = len(raw) // 2
    if not MIN_DIMS <= dims <= MAX_DIMS:
        raise LumosError("invalid_embedding", f"Embedding must have {MIN_DIMS}-{MAX_DIMS} values")
    if not all(math.isfinite(v) for (v,) in struct.iter_unpack("<e", raw)):
        raise LumosError("invalid_embedding", "Embedding contains NaN or infinity")
    return dims


def check_thumb(value: str | None) -> None:
    """Check an optional base64 JPEG thumbnail."""
    if value is None:
        return
    try:
        raw = base64.b64decode(value, validate=True)
    except (binascii.Error, ValueError) as err:
        raise LumosError("invalid_thumb", "Thumbnail is not valid base64") from err
    if len(raw) > MAX_THUMB_BYTES:
        raise LumosError("invalid_thumb", f"Thumbnail is larger than {MAX_THUMB_BYTES} bytes")
    if raw[:2] != b"\xff\xd8":
        raise LumosError("invalid_thumb", "Thumbnail must be a JPEG")


class LumosStore:
    """Lamps, their reference embeddings, and the app installs (devices)."""

    def __init__(self, hass: HomeAssistant) -> None:
        self.hass = hass
        self._store: Store[dict[str, Any]] = Store(hass, STORAGE_VERSION, STORAGE_KEY)
        self.data: dict[str, Any] = {"rev": 0, "lamps": {}, "references": {}, "devices": {}}

    async def async_load(self) -> None:
        if stored := await self._store.async_load():
            self.data.update(stored)

    async def async_save(self) -> None:
        await self._store.async_save(self.data)

    @property
    def rev(self) -> int:
        return self.data["rev"]

    def _changed(self) -> None:
        self.data["rev"] += 1
        self._store.async_delay_save(lambda: self.data, 1.0)
        async_dispatcher_send(self.hass, SIGNAL_REGISTRY, self.data["rev"])

    # Lamps -----------------------------------------------------------------

    def _default_area(self, entity_id: str) -> str | None:
        entry = er.async_get(self.hass).async_get(entity_id)
        if entry is None:
            return None
        if entry.area_id:
            return entry.area_id
        if entry.device_id and (device := dr.async_get(self.hass).async_get(entry.device_id)):
            return device.area_id
        return None

    def upsert_lamp(
        self,
        entity_id: str,
        lamp_id: str | None = None,
        name: str | None = None,
        area_id: str | None = None,
    ) -> dict[str, Any]:
        if entity_id.split(".", 1)[0] not in DOMAINS:
            raise LumosError("invalid_entity", "Only light and switch entities are supported")
        state = self.hass.states.get(entity_id)
        if state is None:
            raise LumosError("entity_not_found", f"{entity_id} does not exist")
        if is_keep_on(state.attributes.get("friendly_name", "")):
            raise LumosError("keep_on", f"{entity_id} is a {KEEP_ON_PREFIX} entity and must stay on")
        lamps = self.data["lamps"]
        if lamp_id is None:
            if any(lamp["entity_id"] == entity_id for lamp in lamps.values()):
                raise LumosError("duplicate", f"{entity_id} is already a lamp")
            lamp_id = ulid_now()
            lamp: dict[str, Any] = {"id": lamp_id, "created": dt_util.utcnow().isoformat()}
        elif lamp_id in lamps:
            lamp = lamps[lamp_id]
        else:
            raise LumosError("not_found", "Lamp not found")
        lamp["entity_id"] = entity_id
        lamp["name"] = name or lamp.get("name") or state.attributes.get("friendly_name", entity_id)
        lamp["area_id"] = area_id if area_id is not None else lamp.get("area_id") or self._default_area(entity_id)
        lamps[lamp_id] = lamp
        self._changed()
        return lamp

    def delete_lamp(self, lamp_id: str) -> None:
        if self.data["lamps"].pop(lamp_id, None) is None:
            raise LumosError("not_found", "Lamp not found")
        refs = self.data["references"]
        for ref_id in [r for r, ref in refs.items() if ref["lamp_id"] == lamp_id]:
            del refs[ref_id]
        self._changed()

    def get_lamp(self, lamp_id: str) -> dict[str, Any]:
        if (lamp := self.data["lamps"].get(lamp_id)) is None:
            raise LumosError("not_found", "Lamp not found")
        return lamp

    # References ------------------------------------------------------------

    def add_reference(
        self,
        lamp_id: str,
        state: str,
        model_id: str,
        embedding: str,
        thumb: str | None = None,
    ) -> dict[str, Any]:
        self.get_lamp(lamp_id)
        if state not in STATES:
            raise LumosError("invalid_state", "State must be on or off")
        dims = decode_embedding(embedding)
        check_thumb(thumb)
        own = [r for r in self.data["references"].values() if r["lamp_id"] == lamp_id]
        if len(own) >= MAX_REFERENCES_PER_LAMP:
            raise LumosError("too_many", f"A lamp can have at most {MAX_REFERENCES_PER_LAMP} references")
        for ref in self.data["references"].values():
            if ref["model_id"] == model_id and ref["dims"] != dims:
                raise LumosError("dims_mismatch", f"Model {model_id} uses {ref['dims']} values, not {dims}")
        ref = {
            "id": ulid_now(),
            "lamp_id": lamp_id,
            "state": state,
            "model_id": model_id,
            "dims": dims,
            "embedding": embedding,
            "thumb": thumb,
            "created": dt_util.utcnow().isoformat(),
        }
        self.data["references"][ref["id"]] = ref
        self._changed()
        return ref

    def delete_reference(self, reference_id: str) -> None:
        if self.data["references"].pop(reference_id, None) is None:
            raise LumosError("not_found", "Reference not found")
        self._changed()

    def clear_references(self, lamp_id: str, model_id: str | None = None) -> int:
        self.get_lamp(lamp_id)
        refs = self.data["references"]
        gone = [
            r
            for r, ref in refs.items()
            if ref["lamp_id"] == lamp_id and (model_id is None or ref["model_id"] == model_id)
        ]
        for ref_id in gone:
            del refs[ref_id]
        if gone:
            self._changed()
        return len(gone)

    # Devices (app installs) -----------------------------------------------

    def set_device(self, device_id: str, name: str, room_entity: str | None) -> dict[str, Any]:
        if room_entity is not None and self.hass.states.get(room_entity) is None:
            raise LumosError("entity_not_found", f"{room_entity} does not exist")
        device = {
            "device_id": device_id,
            "name": name,
            "room_entity": room_entity,
            "updated": dt_util.utcnow().isoformat(),
        }
        self.data["devices"][device_id] = device
        self._store.async_delay_save(lambda: self.data, 1.0)
        async_dispatcher_send(self.hass, SIGNAL_DEVICE, device_id)
        return device

    def get_device(self, device_id: str) -> dict[str, Any] | None:
        return self.data["devices"].get(device_id)

    # Output ----------------------------------------------------------------

    def lamps_payload(self, include_thumbs: bool = False) -> list[dict[str, Any]]:
        by_lamp: dict[str, list[dict[str, Any]]] = {}
        for ref in self.data["references"].values():
            item = {k: ref[k] for k in ("id", "state", "model_id", "dims", "embedding", "created")}
            if include_thumbs:
                item["thumb"] = ref.get("thumb")
            by_lamp.setdefault(ref["lamp_id"], []).append(item)
        return [
            {**lamp, "references": by_lamp.get(lamp_id, [])}
            for lamp_id, lamp in sorted(self.data["lamps"].items(), key=lambda kv: kv[1]["name"].lower())
        ]
