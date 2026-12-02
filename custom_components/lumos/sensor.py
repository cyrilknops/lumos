"""Sensors for Lumos: last command and number of lamps."""

from __future__ import annotations

from typing import Any

from homeassistant.components.sensor import SensorEntity, SensorStateClass
from homeassistant.core import HomeAssistant, callback
from homeassistant.helpers.device_registry import DeviceEntryType, DeviceInfo
from homeassistant.helpers.dispatcher import async_dispatcher_connect
from homeassistant.helpers.entity_platform import AddConfigEntryEntitiesCallback

from . import LumosConfigEntry
from .const import DOMAIN, NAME, SIGNAL_COMMAND, SIGNAL_REGISTRY


async def async_setup_entry(
    hass: HomeAssistant, entry: LumosConfigEntry, async_add_entities: AddConfigEntryEntitiesCallback
) -> None:
    async_add_entities([LastCommandSensor(entry), LampsSensor(entry)])


class _Base(SensorEntity):
    _attr_has_entity_name = True
    _attr_should_poll = False
    _signal: str

    def __init__(self, entry: LumosConfigEntry) -> None:
        self.entry = entry
        self._attr_unique_id = f"{entry.entry_id}_{self._attr_translation_key}"
        self._attr_device_info = DeviceInfo(
            identifiers={(DOMAIN, entry.entry_id)},
            name=NAME,
            manufacturer="cyrilknops",
            entry_type=DeviceEntryType.SERVICE,
        )

    async def async_added_to_hass(self) -> None:
        @callback
        def update(*_: Any) -> None:
            self.async_write_ha_state()

        self.async_on_remove(async_dispatcher_connect(self.hass, self._signal, update))


class LastCommandSensor(_Base):
    _attr_translation_key = "last_command"
    _attr_icon = "mdi:lightbulb-auto"
    _signal = SIGNAL_COMMAND

    @property
    def native_value(self) -> str | None:
        cmd = self.entry.runtime_data.last_command
        return f"{cmd['name']}: {cmd['action']}" if cmd else None

    @property
    def extra_state_attributes(self) -> dict[str, Any] | None:
        return self.entry.runtime_data.last_command


class LampsSensor(_Base):
    _attr_translation_key = "lamps"
    _attr_icon = "mdi:lightbulb-group"
    _attr_state_class = SensorStateClass.MEASUREMENT
    _signal = SIGNAL_REGISTRY

    @property
    def native_value(self) -> int:
        return len(self.entry.runtime_data.store.data["lamps"])

    @property
    def extra_state_attributes(self) -> dict[str, Any]:
        store = self.entry.runtime_data.store
        return {"references": len(store.data["references"]), "rev": store.rev}
