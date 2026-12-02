"""Fixtures for Lumos tests."""

import base64
import struct

from homeassistant.core import HomeAssistant
from homeassistant.helpers import area_registry as ar, entity_registry as er
from homeassistant.setup import async_setup_component
import pytest
from pytest_homeassistant_custom_component.common import MockConfigEntry

from custom_components.lumos.const import DOMAIN

KITCHEN_LIGHT = "light.light_1_keuken_zigbee"
BUREAU_LIGHT = "light.light_1_bureau_velbus"
HAL_SWITCH = "switch.switch_1_hal_velbus"
KAON_SWITCH = "switch.kaon_eetkamer_velbus"
ROOM_SENSOR = "sensor.cyril_phone_room"
DEVICE_ID = "flip7-0123456789"


def emb(values=None, dims=64) -> str:
    values = values or [0.1] * dims
    return base64.b64encode(b"".join(struct.pack("<e", v) for v in values)).decode()


JPEG = base64.b64encode(b"\xff\xd8\xff\xe0" + b"\x00" * 100).decode()


@pytest.fixture(autouse=True)
def auto_enable(enable_custom_integrations):
    yield


@pytest.fixture
async def areas(hass: HomeAssistant):
    reg = ar.async_get(hass)
    return {"keuken": reg.async_create("Keuken").id, "bureau": reg.async_create("Bureau").id}


@pytest.fixture
async def lights(hass: HomeAssistant, areas):
    ent = er.async_get(hass)
    for entity_id, area in ((KITCHEN_LIGHT, "keuken"), (BUREAU_LIGHT, "bureau")):
        e = ent.async_get_or_create("light", "test", entity_id, suggested_object_id=entity_id.split(".")[1])
        ent.async_update_entity(e.entity_id, area_id=areas[area])
        hass.states.async_set(e.entity_id, "off", {"friendly_name": entity_id.split(".")[1].replace("_", " ").title()})
    hass.states.async_set(HAL_SWITCH, "off", {"friendly_name": "Switch 1 Hal Velbus"})
    hass.states.async_set(KAON_SWITCH, "on", {"friendly_name": "KAON Eetkamer Velbus"})
    return [KITCHEN_LIGHT, BUREAU_LIGHT]


@pytest.fixture
async def entry(hass: HomeAssistant, lights) -> MockConfigEntry:
    assert await async_setup_component(hass, "websocket_api", {})
    e = MockConfigEntry(domain=DOMAIN, title="Lumos", data={}, unique_id=DOMAIN)
    e.add_to_hass(hass)
    assert await hass.config_entries.async_setup(e.entry_id)
    await hass.async_block_till_done()
    return e


@pytest.fixture
async def ws(hass: HomeAssistant, entry, hass_ws_client):
    client = await hass_ws_client(hass)
    counter = {"id": 0}

    async def call(type_: str, **kwargs):
        counter["id"] += 1
        await client.send_json({"id": counter["id"], "type": type_, **kwargs})
        return await client.receive_json()

    call.client = client
    call.counter = counter
    return call
