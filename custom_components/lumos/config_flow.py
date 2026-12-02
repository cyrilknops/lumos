"""Config flow for Lumos: one instance, settings in the options."""

from __future__ import annotations

from typing import Any

from homeassistant.config_entries import ConfigEntry, ConfigFlow, ConfigFlowResult, OptionsFlow
from homeassistant.core import callback
from homeassistant.helpers.selector import (
    NumberSelector,
    NumberSelectorConfig,
    NumberSelectorMode,
    SelectOptionDict,
    SelectSelector,
    SelectSelectorConfig,
)
import voluptuous as vol

from .const import (
    CONF_ALLOWED_USERS,
    CONF_ROOM_MAX_AGE,
    CONF_THRESHOLD,
    DEFAULT_ROOM_MAX_AGE,
    DEFAULT_THRESHOLD,
    DOMAIN,
    NAME,
)


class LumosConfigFlow(ConfigFlow, domain=DOMAIN):
    VERSION = 1

    async def async_step_user(self, user_input: dict[str, Any] | None = None) -> ConfigFlowResult:
        await self.async_set_unique_id(DOMAIN)
        self._abort_if_unique_id_configured()
        if user_input is not None:
            return self.async_create_entry(title=NAME, data={})
        return self.async_show_form(step_id="user")

    @staticmethod
    @callback
    def async_get_options_flow(config_entry: ConfigEntry) -> OptionsFlow:
        return LumosOptionsFlow()


class LumosOptionsFlow(OptionsFlow):
    async def async_step_init(self, user_input: dict[str, Any] | None = None) -> ConfigFlowResult:
        if user_input is not None:
            return self.async_create_entry(data=user_input)

        users = [
            SelectOptionDict(value=u.id, label=u.name or u.id)
            for u in await self.hass.auth.async_get_users()
            if u.is_active and not u.system_generated and not u.is_admin
        ]
        opts = self.config_entry.options
        schema: dict[Any, Any] = {
            vol.Required(CONF_THRESHOLD, default=opts.get(CONF_THRESHOLD, DEFAULT_THRESHOLD)): NumberSelector(
                NumberSelectorConfig(min=0.5, max=0.95, step=0.01, mode=NumberSelectorMode.SLIDER)
            ),
            vol.Required(CONF_ROOM_MAX_AGE, default=opts.get(CONF_ROOM_MAX_AGE, DEFAULT_ROOM_MAX_AGE)): NumberSelector(
                NumberSelectorConfig(min=10, max=600, step=5, unit_of_measurement="s", mode=NumberSelectorMode.BOX)
            ),
        }
        if users:
            schema[vol.Optional(CONF_ALLOWED_USERS, default=opts.get(CONF_ALLOWED_USERS, []))] = SelectSelector(
                SelectSelectorConfig(options=users, multiple=True)
            )
        return self.async_show_form(step_id="init", data_schema=vol.Schema(schema))
