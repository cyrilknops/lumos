"""Tests for the Lumos integration."""

from homeassistant.config_entries import SOURCE_USER
from homeassistant.core import HomeAssistant
from homeassistant.data_entry_flow import FlowResultType
from pytest_homeassistant_custom_component.common import async_mock_service

from custom_components.lumos.const import (
    CONF_ALLOWED_USERS,
    CONF_ROOM_MAX_AGE,
    CONF_THRESHOLD,
    DOMAIN,
    EVENT_COMMAND,
)
from custom_components.lumos.diagnostics import async_get_config_entry_diagnostics
from custom_components.lumos.store import decode_embedding

from .conftest import BUREAU_LIGHT, DEVICE_ID, HAL_SWITCH, JPEG, KAON_SWITCH, KITCHEN_LIGHT, ROOM_SENSOR, emb

# Config flow -----------------------------------------------------------------


async def test_config_flow_single_instance(hass: HomeAssistant, lights):
    result = await hass.config_entries.flow.async_init(DOMAIN, context={"source": SOURCE_USER})
    assert result["type"] is FlowResultType.FORM
    result = await hass.config_entries.flow.async_configure(result["flow_id"], {})
    assert result["type"] is FlowResultType.CREATE_ENTRY
    await hass.async_block_till_done()
    result = await hass.config_entries.flow.async_init(DOMAIN, context={"source": SOURCE_USER})
    assert result["type"] is FlowResultType.ABORT


async def test_options_flow(hass: HomeAssistant, entry, hass_admin_user, hass_read_only_user):
    result = await hass.config_entries.options.async_init(entry.entry_id)
    assert result["type"] is FlowResultType.FORM
    result = await hass.config_entries.options.async_configure(
        result["flow_id"],
        {CONF_THRESHOLD: 0.8, CONF_ROOM_MAX_AGE: 30, CONF_ALLOWED_USERS: [hass_read_only_user.id]},
    )
    assert result["type"] is FlowResultType.CREATE_ENTRY
    assert entry.options[CONF_THRESHOLD] == 0.8


async def test_unload(hass: HomeAssistant, entry):
    assert await hass.config_entries.async_unload(entry.entry_id)


# Lamps -------------------------------------------------------------------------


async def test_lamp_upsert_defaults_and_rev(hass: HomeAssistant, ws, areas):
    res = await ws("lumos/lamp/upsert", entity_id=KITCHEN_LIGHT)
    assert res["success"], res
    lamp = res["result"]
    assert lamp["area_id"] == areas["keuken"]
    assert lamp["name"] == "Light 1 Keuken Zigbee"

    res = await ws("lumos/lamp/upsert", lamp_id=lamp["id"], entity_id=KITCHEN_LIGHT, name="Keuken")
    assert res["result"]["name"] == "Keuken"
    assert res["result"]["area_id"] == areas["keuken"]

    res = await ws("lumos/registry")
    assert res["result"]["rev"] == 2
    assert [lamp_["name"] for lamp_ in res["result"]["lamps"]] == ["Keuken"]

    res = await ws("lumos/registry", since_rev=2)
    assert res["result"] == {"rev": 2, "unchanged": True}


async def test_lamp_errors(hass: HomeAssistant, ws):
    res = await ws("lumos/lamp/upsert", entity_id="cover.x")
    assert res["error"]["code"] == "invalid_entity"
    res = await ws("lumos/lamp/upsert", entity_id="light.nope")
    assert res["error"]["code"] == "entity_not_found"
    await ws("lumos/lamp/upsert", entity_id=KITCHEN_LIGHT)
    res = await ws("lumos/lamp/upsert", entity_id=KITCHEN_LIGHT)
    assert res["error"]["code"] == "duplicate"
    res = await ws("lumos/lamp/upsert", lamp_id="missing", entity_id=KITCHEN_LIGHT)
    assert res["error"]["code"] == "not_found"
    res = await ws("lumos/lamp/delete", lamp_id="missing")
    assert res["error"]["code"] == "not_found"


# References --------------------------------------------------------------------


async def test_references(hass: HomeAssistant, ws):
    lamp = (await ws("lumos/lamp/upsert", entity_id=KITCHEN_LIGHT))["result"]
    res = await ws("lumos/reference/add", lamp_id=lamp["id"], state="on", model_id="mnv3", embedding=emb(), thumb=JPEG)
    assert res["success"], res
    assert res["result"]["dims"] == 64
    ref_id = res["result"]["id"]
    await ws("lumos/reference/add", lamp_id=lamp["id"], state="off", model_id="mnv3", embedding=emb())

    reg = (await ws("lumos/registry"))["result"]
    refs = reg["lamps"][0]["references"]
    assert {r["state"] for r in refs} == {"on", "off"}
    assert "thumb" not in refs[0]
    reg = (await ws("lumos/registry", include_thumbs=True))["result"]
    assert any(r["thumb"] == JPEG for r in reg["lamps"][0]["references"])

    res = await ws("lumos/reference/add", lamp_id=lamp["id"], state="on", model_id="mnv3", embedding=emb(dims=32))
    assert res["error"]["code"] == "dims_mismatch"

    assert (await ws("lumos/reference/delete", reference_id=ref_id))["success"]
    res = await ws("lumos/reference/clear", lamp_id=lamp["id"])
    assert res["result"]["removed"] == 1

    # Delete lamp also removes its references
    await ws("lumos/reference/add", lamp_id=lamp["id"], state="on", model_id="mnv3", embedding=emb())
    assert (await ws("lumos/lamp/delete", lamp_id=lamp["id"]))["success"]
    assert entry_refs(hass) == {}


def entry_refs(hass):
    entry = hass.config_entries.async_entries(DOMAIN)[0]
    return entry.runtime_data.store.data["references"]


async def test_reference_validation(hass: HomeAssistant, ws):
    lamp = (await ws("lumos/lamp/upsert", entity_id=KITCHEN_LIGHT))["result"]
    for bad in ("not base64!", "AAA=", emb(dims=8), emb([float("nan")] * 32)):
        res = await ws("lumos/reference/add", lamp_id=lamp["id"], state="on", model_id="m", embedding=bad)
        assert res["error"]["code"] == "invalid_embedding", bad
    res = await ws("lumos/reference/add", lamp_id=lamp["id"], state="on", model_id="m", embedding=emb(), thumb="AAAA")
    assert res["error"]["code"] == "invalid_thumb"
    res = await ws("lumos/reference/add", lamp_id=lamp["id"], state="dim", model_id="m", embedding=emb())
    assert not res["success"]
    assert decode_embedding(emb(dims=128)) == 128


async def test_reference_limit(hass: HomeAssistant, ws):
    lamp = (await ws("lumos/lamp/upsert", entity_id=KITCHEN_LIGHT))["result"]
    for _ in range(40):
        assert (await ws("lumos/reference/add", lamp_id=lamp["id"], state="on", model_id="m", embedding=emb()))[
            "success"
        ]
    res = await ws("lumos/reference/add", lamp_id=lamp["id"], state="on", model_id="m", embedding=emb())
    assert res["error"]["code"] == "too_many"


# Room ----------------------------------------------------------------------------


async def test_room_entities_device_and_room(hass: HomeAssistant, ws, areas):
    hass.states.async_set(
        ROOM_SENSOR,
        "Keuken",
        {"friendly_name": "Cyril phone Room", "room_presence": True, "area_id": areas["keuken"], "last_seen_s": 2.0},
    )
    hass.states.async_set("sensor.other", "x", {"friendly_name": "Other"})

    res = await ws("lumos/room_entities")
    assert [e["entity_id"] for e in res["result"]["entities"]] == [ROOM_SENSOR]

    res = await ws("lumos/room", device_id=DEVICE_ID)
    assert res["result"]["fresh"] is False

    res = await ws("lumos/device/set", device_id=DEVICE_ID, name="Galaxy Z Flip7", room_entity="sensor.missing")
    assert res["error"]["code"] == "entity_not_found"
    res = await ws("lumos/device/set", device_id=DEVICE_ID, name="Galaxy Z Flip7", room_entity=ROOM_SENSOR)
    assert res["success"]

    room = (await ws("lumos/room", device_id=DEVICE_ID))["result"]
    assert room == {
        "room_entity": ROOM_SENSOR,
        "area_id": areas["keuken"],
        "area_name": "Keuken",
        "age_s": 2.0,
        "fresh": True,
    }

    hass.states.async_set(
        ROOM_SENSOR, "Keuken", {"room_presence": True, "area_id": areas["keuken"], "last_seen_s": 120}
    )
    assert (await ws("lumos/room", device_id=DEVICE_ID))["result"]["fresh"] is False

    hass.states.async_set(ROOM_SENSOR, "unknown", {"room_presence": True})
    assert (await ws("lumos/room", device_id=DEVICE_ID))["result"]["area_id"] is None


async def test_room_plain_sensor_by_area_name(hass: HomeAssistant, ws, areas):
    hass.states.async_set("sensor.plain_room", "Bureau")
    await ws("lumos/device/set", device_id=DEVICE_ID, name="Phone", room_entity="sensor.plain_room")
    room = (await ws("lumos/room", device_id=DEVICE_ID))["result"]
    assert room["area_id"] == areas["bureau"]
    assert room["fresh"] is True


# Command ---------------------------------------------------------------------------


async def test_command(hass: HomeAssistant, ws):
    calls = async_mock_service(hass, "light", "turn_on")
    events = []
    hass.bus.async_listen(EVENT_COMMAND, events.append)
    lamp = (await ws("lumos/lamp/upsert", entity_id=BUREAU_LIGHT, name="Bureau"))["result"]

    res = await ws("lumos/command", lamp_id=lamp["id"], action="on", score=0.5)
    assert res["result"]["ok"] is False
    assert res["result"]["reason"] == "low_score"
    assert not calls

    res = await ws(
        "lumos/command",
        lamp_id=lamp["id"],
        action="on",
        score=0.91,
        margin=0.12,
        device_id=DEVICE_ID,
        transcript="zet dit licht aan",
    )
    assert res["result"]["ok"] is True
    assert res["result"]["name"] == "Bureau"
    assert calls[0].data["entity_id"] == BUREAU_LIGHT
    await hass.async_block_till_done()
    assert events[0].data["transcript"] == "zet dit licht aan"

    state = hass.states.get("sensor.lumos_last_command")
    assert state.state == "Bureau: on"
    assert state.attributes["score"] == 0.91

    res = await ws("lumos/command", lamp_id="missing", action="on", score=0.9)
    assert res["error"]["code"] == "not_found"
    res = await ws("lumos/command", lamp_id=lamp["id"], action="dim", score=0.9)
    assert not res["success"]


async def test_command_threshold_option(hass: HomeAssistant, ws, entry):
    async_mock_service(hass, "light", "turn_off")
    hass.config_entries.async_update_entry(entry, options={CONF_THRESHOLD: 0.95})
    lamp = (await ws("lumos/lamp/upsert", entity_id=BUREAU_LIGHT))["result"]
    res = await ws("lumos/command", lamp_id=lamp["id"], action="off", score=0.9)
    assert res["result"]["threshold"] == 0.95


async def test_command_entity_removed(hass: HomeAssistant, ws):
    lamp = (await ws("lumos/lamp/upsert", entity_id=BUREAU_LIGHT))["result"]
    hass.states.async_remove(BUREAU_LIGHT)
    res = await ws("lumos/command", lamp_id=lamp["id"], action="on", score=0.9)
    assert res["error"]["code"] == "entity_not_found"


# Permissions -----------------------------------------------------------------------


async def test_non_admin(hass: HomeAssistant, entry, hass_ws_client, hass_read_only_access_token, hass_read_only_user):
    client = await hass_ws_client(hass, hass_read_only_access_token)
    await client.send_json({"id": 1, "type": "lumos/registry"})
    res = await client.receive_json()
    assert res["error"]["code"] == "unauthorized"

    hass.config_entries.async_update_entry(entry, options={CONF_ALLOWED_USERS: [hass_read_only_user.id]})
    await client.send_json({"id": 2, "type": "lumos/registry"})
    res = await client.receive_json()
    assert res["success"]


async def test_not_loaded(hass: HomeAssistant, ws, entry):
    await hass.config_entries.async_unload(entry.entry_id)
    res = await ws("lumos/info")
    assert res["error"]["code"] == "not_loaded"


# Subscribe -------------------------------------------------------------------------


async def test_subscribe(hass: HomeAssistant, ws, areas):
    hass.states.async_set(ROOM_SENSOR, "Keuken", {"room_presence": True, "area_id": areas["keuken"], "last_seen_s": 1})
    client = ws.client

    res = await ws("lumos/subscribe", device_id=DEVICE_ID)
    assert res["success"]
    sub_id = res["id"]
    first = await client.receive_json()
    assert first["event"] == {"type": "registry", "rev": 0}
    second = await client.receive_json()
    assert second["event"]["type"] == "room"
    assert second["event"]["area_id"] is None

    # Pick room entity: subscription follows it
    await client.send_json(
        {"id": 100, "type": "lumos/device/set", "device_id": DEVICE_ID, "name": "P", "room_entity": ROOM_SENSOR}
    )
    msgs = [await client.receive_json(), await client.receive_json()]
    room_msg = next(m for m in msgs if m.get("event"))
    assert room_msg["id"] == sub_id
    assert room_msg["event"]["area_id"] == areas["keuken"]

    # Room change pushes an event
    hass.states.async_set(ROOM_SENSOR, "Bureau", {"room_presence": True, "area_id": areas["bureau"], "last_seen_s": 1})
    msg = await client.receive_json()
    assert msg["event"]["area_id"] == areas["bureau"]

    # Same area, new attributes: no event. Registry change: event.
    hass.states.async_set(ROOM_SENSOR, "Bureau", {"room_presence": True, "area_id": areas["bureau"], "last_seen_s": 3})
    await client.send_json({"id": 101, "type": "lumos/lamp/upsert", "entity_id": KITCHEN_LIGHT})
    msgs = [await client.receive_json(), await client.receive_json()]
    assert any(m.get("event") == {"type": "registry", "rev": 1} for m in msgs)

    await client.send_json({"id": 102, "type": "unsubscribe_events", "subscription": sub_id})
    assert (await client.receive_json())["success"]


# Info, sensors, diagnostics ----------------------------------------------------------


async def test_info_sensors_diagnostics(hass: HomeAssistant, ws, entry):
    info = (await ws("lumos/info"))["result"]
    assert info == {"name": "Lumos", "rev": 0, "threshold": 0.7, "room_max_age": 60}
    lamp = (await ws("lumos/lamp/upsert", entity_id=KITCHEN_LIGHT))["result"]
    await ws("lumos/reference/add", lamp_id=lamp["id"], state="on", model_id="m", embedding=emb(), thumb=JPEG)
    await hass.async_block_till_done()
    lamps = hass.states.get("sensor.lumos_lamps")
    assert lamps.state == "1"
    assert lamps.attributes["references"] == 1

    diag = await async_get_config_entry_diagnostics(hass, entry)
    ref = diag["references"][0]
    assert "embedding" not in ref and "thumb" not in ref and ref["has_thumb"] is True


async def test_store_persists(hass: HomeAssistant, ws, entry, hass_storage):
    await ws("lumos/lamp/upsert", entity_id=KITCHEN_LIGHT)
    await hass.config_entries.async_unload(entry.entry_id)
    assert hass_storage[DOMAIN]["data"]["rev"] == 1
    assert await hass.config_entries.async_setup(entry.entry_id)
    assert len(entry.runtime_data.store.data["lamps"]) == 1


# Switches -------------------------------------------------------------------------------


async def test_switch_lamp(hass: HomeAssistant, ws):
    calls = async_mock_service(hass, "switch", "toggle")
    lamp = (await ws("lumos/lamp/upsert", entity_id=HAL_SWITCH))["result"]
    assert lamp["name"] == "Switch 1 Hal Velbus"
    res = await ws("lumos/command", lamp_id=lamp["id"], action="toggle", score=0.9)
    assert res["result"]["ok"] is True
    assert calls[0].data["entity_id"] == HAL_SWITCH


async def test_keep_on_refused(hass: HomeAssistant, ws, entry):
    res = await ws("lumos/lamp/upsert", entity_id=KAON_SWITCH)
    assert res["error"]["code"] == "keep_on"
    res = await ws("lumos/lamp/upsert", entity_id="cover.x")
    assert res["error"]["code"] == "invalid_entity"

    # A lamp renamed to KAON after teaching: only "on" is allowed
    async_mock_service(hass, "switch", "turn_off")
    lamp = (await ws("lumos/lamp/upsert", entity_id=HAL_SWITCH))["result"]
    hass.states.async_set(HAL_SWITCH, "on", {"friendly_name": "KAON Hal"})
    res = await ws("lumos/command", lamp_id=lamp["id"], action="off", score=0.9)
    assert res["error"]["code"] == "keep_on"
