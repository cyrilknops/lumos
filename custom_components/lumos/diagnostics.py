"""Diagnostics for Lumos. Embeddings and thumbnails are left out."""

from __future__ import annotations

from typing import Any

from homeassistant.core import HomeAssistant

from . import LumosConfigEntry


async def async_get_config_entry_diagnostics(hass: HomeAssistant, entry: LumosConfigEntry) -> dict[str, Any]:
    data = entry.runtime_data.store.data
    return {
        "options": dict(entry.options),
        "rev": data["rev"],
        "lamps": list(data["lamps"].values()),
        "references": [
            {k: v for k, v in ref.items() if k not in ("embedding", "thumb")} | {"has_thumb": bool(ref.get("thumb"))}
            for ref in data["references"].values()
        ],
        "devices": list(data["devices"].values()),
        "last_command": entry.runtime_data.last_command,
    }
