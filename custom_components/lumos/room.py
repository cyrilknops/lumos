"""Room lookup from a room_presence sensor (or any sensor whose state is an area name)."""

from __future__ import annotations

from dataclasses import asdict, dataclass
from typing import Any

from homeassistant.const import STATE_UNAVAILABLE, STATE_UNKNOWN
from homeassistant.core import HomeAssistant
from homeassistant.helpers import area_registry as ar
from homeassistant.util import dt as dt_util


@dataclass
class Room:
    room_entity: str | None
    area_id: str | None
    area_name: str | None
    age_s: float | None
    fresh: bool

    def as_dict(self) -> dict[str, Any]:
        return asdict(self)


def room_entities(hass: HomeAssistant) -> list[dict[str, Any]]:
    """Sensors that the app can pick: room_presence room sensors first."""
    out = []
    for state in hass.states.async_all("sensor"):
        if state.attributes.get("room_presence") is True:
            out.append(
                {
                    "entity_id": state.entity_id,
                    "name": state.attributes.get("friendly_name", state.entity_id),
                    "state": state.state,
                    "area_id": state.attributes.get("area_id"),
                }
            )
    return sorted(out, key=lambda e: e["name"].lower())


def current_room(hass: HomeAssistant, room_entity: str | None, max_age: float) -> Room:
    """Return the room of the device. fresh is False when the value must not be used."""
    if not room_entity:
        return Room(None, None, None, None, False)
    state = hass.states.get(room_entity)
    if state is None or state.state in (STATE_UNKNOWN, STATE_UNAVAILABLE, ""):
        return Room(room_entity, None, None, None, False)

    areas = ar.async_get(hass)
    area_id = state.attributes.get("area_id")
    if area_id is None:
        # A plain sensor: the state is the area name (or the area id)
        area = areas.async_get_area(state.state) or areas.async_get_area_by_name(state.state)
        area_id = area.id if area else None
    area = areas.async_get_area(area_id) if area_id else None

    last_seen = state.attributes.get("last_seen_s")
    if isinstance(last_seen, (int, float)):
        age = float(last_seen)
    else:
        age = (dt_util.utcnow() - state.last_updated).total_seconds()

    return Room(
        room_entity=room_entity,
        area_id=area_id,
        area_name=area.name if area else state.state,
        age_s=round(age, 1),
        fresh=area_id is not None and age <= max_age,
    )
