"""Lumos: look at a lamp with Ray-Ban Meta glasses and switch it by voice."""

from __future__ import annotations

from dataclasses import dataclass, field
from typing import Any

from homeassistant.config_entries import ConfigEntry
from homeassistant.const import Platform
from homeassistant.core import HomeAssistant
from homeassistant.helpers import config_validation as cv
from homeassistant.helpers.typing import ConfigType

from .const import DOMAIN
from .store import LumosStore
from .websocket_api import async_register

PLATFORMS = [Platform.SENSOR]
CONFIG_SCHEMA = cv.config_entry_only_config_schema(DOMAIN)


@dataclass
class LumosData:
    store: LumosStore
    last_command: dict[str, Any] | None = field(default=None)


type LumosConfigEntry = ConfigEntry[LumosData]


async def async_setup(hass: HomeAssistant, config: ConfigType) -> bool:
    async_register(hass)
    return True


async def async_setup_entry(hass: HomeAssistant, entry: LumosConfigEntry) -> bool:
    store = LumosStore(hass)
    await store.async_load()
    entry.runtime_data = LumosData(store)
    await hass.config_entries.async_forward_entry_setups(entry, PLATFORMS)
    return True


async def async_unload_entry(hass: HomeAssistant, entry: LumosConfigEntry) -> bool:
    await entry.runtime_data.store.async_save()
    return await hass.config_entries.async_unload_platforms(entry, PLATFORMS)
