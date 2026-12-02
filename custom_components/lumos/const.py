"""Constants for Lumos."""

from __future__ import annotations

from typing import Final

DOMAIN: Final = "lumos"
NAME: Final = "Lumos"

STORAGE_KEY: Final = DOMAIN
STORAGE_VERSION: Final = 1

# Options
CONF_THRESHOLD: Final = "threshold"
CONF_ROOM_MAX_AGE: Final = "room_max_age"
CONF_ALLOWED_USERS: Final = "allowed_users"

DEFAULT_THRESHOLD: Final = 0.70
DEFAULT_ROOM_MAX_AGE: Final = 60

# Limits
MIN_DIMS: Final = 16
MAX_DIMS: Final = 4096
MAX_REFERENCES_PER_LAMP: Final = 40
MAX_THUMB_BYTES: Final = 64_000

ACTIONS: Final = ("on", "off", "toggle")
STATES: Final = ("on", "off")
LIGHT_SERVICES: Final = {"on": "turn_on", "off": "turn_off", "toggle": "toggle"}
# Lamps can be lights or switches (a relay with a lamp behind it)
DOMAINS: Final = ("light", "switch")
# Entities whose name starts with this must stay on (they power smart bulbs)
KEEP_ON_PREFIX: Final = "KAON"

EVENT_COMMAND: Final = f"{DOMAIN}_command"
SIGNAL_REGISTRY: Final = f"{DOMAIN}_registry"
SIGNAL_COMMAND: Final = f"{DOMAIN}_command"
SIGNAL_DEVICE: Final = f"{DOMAIN}_device"
