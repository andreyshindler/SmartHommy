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

    const val SENSOR_JSON = """{
      "id": "d6", "integrationId": "tuya", "externalId": "bf06", "name": "Hall sensor", "kind": "sensor", "online": true,
      "capabilities": [
        {"type": "Sensor", "state": {"kind": "motion", "value": false}},
        {"type": "Sensor", "state": {"kind": "battery", "value": 80, "unit": "%"}}
      ]
    }"""

    /** GET /automations as the backend sends it, one of each trigger type. */
    const val AUTOMATIONS_JSON = """{"automations": [
      {"id": "a1", "name": "Porch light at sunset", "enabled": true,
       "trigger": {"type": "sun", "event": "sunset", "offsetMinutes": -15},
       "conditions": [], "actions": [{"type": "device", "deviceId": "d1", "command": {"capability": "OnOff", "params": {"on": true}}}],
       "lastRunAt": "2026-12-03T15:47:00Z", "lastStatus": "ok", "lastError": null,
       "nextRunAt": "2026-12-04T15:46:00Z", "problems": []},
      {"id": "a2", "name": "Hall light on motion", "enabled": true,
       "trigger": {"type": "device", "deviceId": "d6", "attribute": "motion", "op": "eq", "value": true, "forMinutes": 0},
       "conditions": [{"type": "sun", "is": "down"}, {"type": "time", "after": "22:00", "before": "06:00"}],
       "actions": [
         {"type": "device", "deviceId": "d1", "command": {"capability": "Brightness", "params": {"brightness": 30}}},
         {"type": "delay", "seconds": 300},
         {"type": "device", "deviceId": "d1", "command": {"capability": "OnOff", "params": {"on": false}}}
       ],
       "lastRunAt": "2026-12-04T06:12:00Z", "lastStatus": "error", "lastError": "Desk lamp: device offline",
       "nextRunAt": null, "problems": []},
      {"id": "a3", "name": "Wake up", "enabled": false,
       "trigger": {"type": "time", "at": "07:00", "days": [1, 2, 3, 4, 5]},
       "conditions": [{"type": "state", "deviceId": "d2", "attribute": "ambient", "op": "lt", "value": 18}],
       "actions": [{"type": "scene", "sceneId": "s1"}],
       "lastRunAt": null, "lastStatus": null, "lastError": null, "nextRunAt": null,
       "problems": []}
    ]}"""

    const val SCENES_JSON = """{"scenes": [
      {"id": "s1", "name": "Good morning", "icon": "sun", "sortOrder": 0, "actions": [
        {"deviceId": "d3", "command": {"capability": "OpenClose", "params": {"percent": 100}}},
        {"deviceId": "d2", "command": {"capability": "Thermostat", "params": {"mode": "heat", "target": 21}}}
      ]},
      {"id": "s2", "name": "Movie night", "icon": "film", "sortOrder": 1, "actions": [
        {"deviceId": "d1", "command": {"capability": "Brightness", "params": {"brightness": 20}}},
        {"deviceId": "d3", "command": {"capability": "OpenClose", "params": {"percent": 0}}}
      ]}
    ]}"""

    const val SETTINGS_JSON = """{"timeZone": "Europe/London", "latitude": 51.5072, "longitude": -0.1276}"""

    const val CAMERA_JSON = """{
      "id": "d7", "integrationId": "tuya", "externalId": "bf07", "name": "Door camera", "kind": "camera", "online": true,
      "capabilities": [{"type": "OnOff", "state": {"on": true}}]
    }"""

    /** A Nest speaker from the Google Cast integration, playing music. */
    const val SPEAKER_JSON = """{
      "id": "d8", "integrationId": "cast", "externalId": "cast-kitchen", "name": "Kitchen speaker", "kind": "speaker", "online": true,
      "capabilities": [
        {"type": "Volume", "state": {"level": 40, "muted": false}},
        {"type": "Media", "state": {"status": "playing", "app": "Spotify", "title": "Here Comes the Sun", "artist": "The Beatles"}}
      ]
    }"""

    /** GET /google when linked, as the backend sends it. */
    const val GOOGLE_JSON = """{
      "configured": true,
      "fulfillmentUrl": "https://home.example.com/google/fulfillment",
      "authorizeUrl": "https://home.example.com/oauth/authorize",
      "tokenUrl": "https://home.example.com/oauth/token",
      "linked": true, "linkedAt": "2026-12-02T18:04:00Z", "lastUsedAt": "2026-12-04T11:41:00Z",
      "reportState": true, "unlockByVoice": false,
      "hiddenDeviceIds": ["d5"], "hiddenSceneIds": [],
      "unsupportedDeviceIds": ["d6", "d7"]
    }"""

    /** GET /push when set up, with another phone already registered. */
    /** GET /presence: this phone ("p-me") is away, another phone is home. */
    const val PRESENCE_JSON = """{"anyoneHome": true, "phones": [
      {"id": "p-me", "name": "Pixel 9", "home": false, "updatedAt": "2026-12-04T08:14:00Z"},
      {"id": "p-sam", "name": "Sam's phone", "home": true, "updatedAt": "2026-12-04T11:02:00Z"}
    ]}"""

    const val PUSH_JSON = """{
      "configured": true,
      "firebase": {"projectId": "smarthommy-push", "applicationId": "1:123:android:abc", "apiKey": "AIzaTest", "senderId": "123"},
      "devices": [{"id": "fedcba9876543210", "name": "Tablet", "createdAt": "2026-11-20T09:00:00Z", "lastSeenAt": "2026-12-03T19:12:00Z"}]
    }"""
}
