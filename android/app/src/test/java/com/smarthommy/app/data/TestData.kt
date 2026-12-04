package com.smarthommy.app.data

object TestData {
    const val LAMP_JSON = """{
      "id": "d1", "integrationId": "tuya", "externalId": "bf01", "name": "Desk lamp", "roomId": null,
      "kind": "light", "online": true, "favourite": false, "updatedAt": "2026-12-01T10:00:00Z",
      "capabilities": [
        {"type": "OnOff", "state": {"on": true}},
        {"type": "Brightness", "state": {"brightness": 40}},
        {"type": "ColorRgb", "state": {"hex": "#F7B538"}},
        {"type": "Fan", "speed": 3},
        {"type": "Sensor", "state": {"kind": "power", "value": 12.5, "unit": "W"}},
        {"type": "Sensor", "state": {"kind": "motion", "value": true}}
      ]
    }"""

    const val HEATER_JSON = """{
      "id": "d2", "integrationId": "tuya", "externalId": "bf02", "name": "Bedroom heater", "roomId": "r1",
      "kind": "thermostat", "online": true,
      "capabilities": [
        {"type": "Thermostat", "state": {"mode": "heat", "target": 21, "ambient": 19.5},
         "range": {"min": 5, "max": 30, "step": 0.5}, "modes": ["off", "heat"]},
        {"type": "Sensor", "state": {"kind": "temperature", "value": 20.5, "unit": "°C"}},
        {"type": "Sensor", "state": {"kind": "power", "value": 1487.5, "unit": "W"}}
      ]
    }"""

    const val BLIND_JSON = """{
      "id": "d3", "integrationId": "tuya", "externalId": "bf03", "name": "Blinds", "kind": "blinds", "online": true,
      "capabilities": [{"type": "OpenClose", "state": {"percent": 30}}]
    }"""

    fun home(vararg devices: String) = """{
      "summary": {"devicesOnline": 0, "devicesTotal": 0},
      "rooms": [{"id": "r1", "name": "Bedroom"}],
      "devices": [${devices.joinToString(",")}],
      "integrations": [{"id": "tuya", "displayName": "Tuya Cloud", "status": "connected"}]
    }"""
}
