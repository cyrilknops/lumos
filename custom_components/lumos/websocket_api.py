"""WebSocket API for the Lumos Android app."""

from __future__ import annotations

from collections.abc import Callable
from typing import Any

from homeassistant.components import websocket_api
from homeassistant.config_entries import ConfigEntryState
from homeassistant.core import Event, EventStateChangedData, HomeAssistant, callback
from homeassistant.exceptions import HomeAssistantError
from homeassistant.helpers.dispatcher import async_dispatcher_connect, async_dispatcher_send
from homeassistant.helpers.event import async_track_state_change_event
from homeassistant.util import dt as dt_util
import voluptuous as vol

from .const import (
    ACTIONS,
    CONF_ALLOWED_USERS,
    CONF_ROOM_MAX_AGE,
    CONF_THRESHOLD,
    DEFAULT_ROOM_MAX_AGE,
    DEFAULT_THRESHOLD,
    DOMAIN,
    EVENT_COMMAND,
    LIGHT_SERVICES,
    NAME,
    SIGNAL_COMMAND,
    SIGNAL_DEVICE,
    SIGNAL_REGISTRY,
    STATES,
)
from .room import current_room, room_entities
from .store import LumosError, is_keep_on

type Msg = dict[str, Any]
type Conn = websocket_api.ActiveConnection


@callback
def async_register(hass: HomeAssistant) -> None:
    for handler in (
        ws_info,
        ws_registry,
        ws_lamp_upsert,
        ws_lamp_delete,
        ws_reference_add,
        ws_reference_delete,
        ws_reference_clear,
        ws_room_entities,
        ws_device_set,
        ws_room,
        ws_command,
        ws_subscribe,
    ):
        websocket_api.async_register_command(hass, handler)


def _entry(hass: HomeAssistant, connection: Conn, msg: Msg):
    """Return the loaded entry, or send an error and return None."""
    entry = next(
        (e for e in hass.config_entries.async_entries(DOMAIN) if e.state is ConfigEntryState.LOADED),
        None,
    )
    if entry is None:
        connection.send_error(msg["id"], "not_loaded", "Lumos is not set up")
        return None
    user = connection.user
    if not (user.is_admin or user.id in entry.options.get(CONF_ALLOWED_USERS, [])):
        connection.send_error(msg["id"], websocket_api.ERR_UNAUTHORIZED, "User is not allowed to use Lumos")
        return None
    return entry


def _guard(fn: Callable[..., Any]) -> Callable[..., Any]:
    """Turn a LumosError into a WebSocket error."""

    def wrapper(hass: HomeAssistant, connection: Conn, msg: Msg) -> None:
        if (entry := _entry(hass, connection, msg)) is None:
            return
        try:
            result = fn(hass, connection, msg, entry)
        except LumosError as err:
            connection.send_error(msg["id"], err.code, str(err))
            return
        connection.send_result(msg["id"], result)

    return wrapper


def _settings(entry) -> dict[str, Any]:
    return {
        "threshold": entry.options.get(CONF_THRESHOLD, DEFAULT_THRESHOLD),
        "room_max_age": entry.options.get(CONF_ROOM_MAX_AGE, DEFAULT_ROOM_MAX_AGE),
    }


def _room(hass: HomeAssistant, entry, device_id: str | None) -> dict[str, Any]:
    device = entry.runtime_data.store.get_device(device_id) if device_id else None
    return current_room(
        hass,
        device["room_entity"] if device else None,
        _settings(entry)["room_max_age"],
    ).as_dict()


@websocket_api.websocket_command({vol.Required("type"): "lumos/info"})
@callback
@_guard
def ws_info(hass, connection, msg, entry):
    return {"name": NAME, "rev": entry.runtime_data.store.rev, **_settings(entry)}


@websocket_api.websocket_command(
    {
        vol.Required("type"): "lumos/registry",
        vol.Optional("since_rev"): int,
        vol.Optional("include_thumbs", default=False): bool,
    }
)
@callback
@_guard
def ws_registry(hass, connection, msg, entry):
    store = entry.runtime_data.store
    if msg.get("since_rev") == store.rev:
        return {"rev": store.rev, "unchanged": True}
    return {"rev": store.rev, "unchanged": False, "lamps": store.lamps_payload(msg["include_thumbs"])}


@websocket_api.websocket_command(
    {
        vol.Required("type"): "lumos/lamp/upsert",
        vol.Optional("lamp_id"): str,
        vol.Required("entity_id"): str,
        vol.Optional("name"): vol.All(str, vol.Length(min=1, max=80)),
        vol.Optional("area_id"): vol.Any(str, None),
    }
)
@callback
@_guard
def ws_lamp_upsert(hass, connection, msg, entry):
    return entry.runtime_data.store.upsert_lamp(
        msg["entity_id"], msg.get("lamp_id"), msg.get("name"), msg.get("area_id")
    )


@websocket_api.websocket_command({vol.Required("type"): "lumos/lamp/delete", vol.Required("lamp_id"): str})
@callback
@_guard
def ws_lamp_delete(hass, connection, msg, entry):
    entry.runtime_data.store.delete_lamp(msg["lamp_id"])
    return {"rev": entry.runtime_data.store.rev}


@websocket_api.websocket_command(
    {
        vol.Required("type"): "lumos/reference/add",
        vol.Required("lamp_id"): str,
        vol.Required("state"): vol.In(STATES),
        vol.Required("model_id"): vol.All(str, vol.Length(min=1, max=64)),
        vol.Required("embedding"): str,
        vol.Optional("thumb"): vol.Any(str, None),
    }
)
@callback
@_guard
def ws_reference_add(hass, connection, msg, entry):
    store = entry.runtime_data.store
    ref = store.add_reference(msg["lamp_id"], msg["state"], msg["model_id"], msg["embedding"], msg.get("thumb"))
    return {"id": ref["id"], "dims": ref["dims"], "rev": store.rev}


@websocket_api.websocket_command({vol.Required("type"): "lumos/reference/delete", vol.Required("reference_id"): str})
@callback
@_guard
def ws_reference_delete(hass, connection, msg, entry):
    entry.runtime_data.store.delete_reference(msg["reference_id"])
    return {"rev": entry.runtime_data.store.rev}


@websocket_api.websocket_command(
    {
        vol.Required("type"): "lumos/reference/clear",
        vol.Required("lamp_id"): str,
        vol.Optional("model_id"): str,
    }
)
@callback
@_guard
def ws_reference_clear(hass, connection, msg, entry):
    removed = entry.runtime_data.store.clear_references(msg["lamp_id"], msg.get("model_id"))
    return {"removed": removed, "rev": entry.runtime_data.store.rev}


@websocket_api.websocket_command({vol.Required("type"): "lumos/room_entities"})
@callback
@_guard
def ws_room_entities(hass, connection, msg, entry):
    return {"entities": room_entities(hass)}


@websocket_api.websocket_command(
    {
        vol.Required("type"): "lumos/device/set",
        vol.Required("device_id"): vol.All(str, vol.Length(min=8, max=64)),
        vol.Required("name"): vol.All(str, vol.Length(min=1, max=80)),
        vol.Optional("room_entity"): vol.Any(str, None),
    }
)
@callback
@_guard
def ws_device_set(hass, connection, msg, entry):
    return entry.runtime_data.store.set_device(msg["device_id"], msg["name"], msg.get("room_entity"))


@websocket_api.websocket_command({vol.Required("type"): "lumos/room", vol.Required("device_id"): str})
@callback
@_guard
def ws_room(hass, connection, msg, entry):
    return _room(hass, entry, msg["device_id"])


@websocket_api.websocket_command(
    {
        vol.Required("type"): "lumos/command",
        vol.Required("lamp_id"): str,
        vol.Required("action"): vol.In(ACTIONS),
        vol.Required("score"): vol.All(vol.Coerce(float), vol.Range(min=-1, max=1)),
        vol.Optional("margin"): vol.All(vol.Coerce(float), vol.Range(min=0, max=2)),
        vol.Optional("device_id"): str,
        vol.Optional("transcript"): vol.All(str, vol.Length(max=200)),
    }
)
@websocket_api.async_response
async def ws_command(hass: HomeAssistant, connection: Conn, msg: Msg) -> None:
    if (entry := _entry(hass, connection, msg)) is None:
        return
    store = entry.runtime_data.store
    try:
        lamp = store.get_lamp(msg["lamp_id"])
    except LumosError as err:
        connection.send_error(msg["id"], err.code, str(err))
        return

    threshold = _settings(entry)["threshold"]
    if msg["score"] < threshold:
        connection.send_result(
            msg["id"], {"ok": False, "reason": "low_score", "threshold": threshold, "name": lamp["name"]}
        )
        return
    state = hass.states.get(lamp["entity_id"])
    if state is None:
        connection.send_error(msg["id"], "entity_not_found", f"{lamp['entity_id']} does not exist")
        return
    if is_keep_on(state.attributes.get("friendly_name", "")) and msg["action"] != "on":
        connection.send_error(msg["id"], "keep_on", f"{lamp['entity_id']} must stay on")
        return

    try:
        await hass.services.async_call(
            lamp["entity_id"].split(".", 1)[0],
            LIGHT_SERVICES[msg["action"]],
            {"entity_id": lamp["entity_id"]},
            blocking=True,
            context=connection.context(msg),
        )
    except HomeAssistantError as err:
        connection.send_error(msg["id"], "service_failed", str(err))
        return

    record = {
        "lamp_id": lamp["id"],
        "entity_id": lamp["entity_id"],
        "name": lamp["name"],
        "action": msg["action"],
        "score": round(msg["score"], 3),
        "margin": round(msg["margin"], 3) if "margin" in msg else None,
        "device_id": msg.get("device_id"),
        "transcript": msg.get("transcript"),
        "time": dt_util.utcnow().isoformat(),
    }
    entry.runtime_data.last_command = record
    hass.bus.async_fire(EVENT_COMMAND, record, context=connection.context(msg))
    async_dispatcher_send(hass, SIGNAL_COMMAND)

    new_state = hass.states.get(lamp["entity_id"])
    connection.send_result(
        msg["id"], {"ok": True, "name": lamp["name"], "state": new_state.state if new_state else None}
    )


@websocket_api.websocket_command({vol.Required("type"): "lumos/subscribe", vol.Optional("device_id"): str})
@callback
def ws_subscribe(hass: HomeAssistant, connection: Conn, msg: Msg) -> None:
    """Push registry changes, and room changes for one device."""
    if (entry := _entry(hass, connection, msg)) is None:
        return
    device_id = msg.get("device_id")
    room_unsub: list[Callable[[], None]] = []
    last_area: list[str | None] = [object()]  # type: ignore[list-item]

    @callback
    def send(payload: dict[str, Any]) -> None:
        connection.send_message(websocket_api.event_message(msg["id"], payload))

    @callback
    def on_registry(rev: int) -> None:
        send({"type": "registry", "rev": rev})

    @callback
    def push_room(force: bool = False) -> None:
        room = _room(hass, entry, device_id)
        if force or room["area_id"] != last_area[0]:
            last_area[0] = room["area_id"]
            send({"type": "room", **room})

    @callback
    def on_room_state(event: Event[EventStateChangedData]) -> None:
        push_room()

    @callback
    def track_room(changed_device: str | None = None) -> None:
        if changed_device is not None and changed_device != device_id:
            return
        while room_unsub:
            room_unsub.pop()()
        device = entry.runtime_data.store.get_device(device_id) if device_id else None
        if device and device.get("room_entity"):
            room_unsub.append(async_track_state_change_event(hass, [device["room_entity"]], on_room_state))
        if changed_device is not None:
            push_room(force=True)

    unsubs = [
        async_dispatcher_connect(hass, SIGNAL_REGISTRY, on_registry),
        async_dispatcher_connect(hass, SIGNAL_DEVICE, track_room),
    ]
    track_room()

    @callback
    def unsubscribe() -> None:
        for unsub in unsubs + room_unsub:
            unsub()

    connection.subscriptions[msg["id"]] = unsubscribe
    connection.send_result(msg["id"])
    send({"type": "registry", "rev": entry.runtime_data.store.rev})
    if device_id:
        push_room(force=True)
