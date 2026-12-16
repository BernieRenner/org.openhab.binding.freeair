<p align="center">
  <img src="src/main/resources/icon.svg" alt="freeAir" width="110">
</p>

<h1 align="center">FreeAir Binding for openHAB</h1>

<p align="center">
  Monitor and control your <a href="https://www.blumartin.de">bluMartin freeAir</a> ventilation units via FreeAir Connect.
</p>

<p align="center">
  <img src="https://img.shields.io/badge/openHAB-5.2%20%7C%205.3-e64a19?logo=openhab&logoColor=white" alt="openHAB 5.2 | 5.3">
  <img src="https://img.shields.io/badge/Java-21-007396" alt="Java 21">
  <img src="https://img.shields.io/badge/License-EPL--2.0-blue" alt="License: EPL-2.0">
</p>

> [!NOTE]
> This is an unofficial, community-built binding. It is not affiliated with or endorsed by bluMartin GmbH.

---

## Features

- 🌡️ **Air values**: temperatures, humidity, CO2 and air pressure
- 💨 **Ventilation**: fan speeds, air flow and vent positions
- 🎛️ **Control** of the comfort level and the operation mode
- 🧽 **Filter status** of the supply and extract filter, with operating hours
- ♻️ **Efficiency**: recovered heat in watts and percent
- ⚠️ **Diagnostics**: error texts, signal strength, and a warning if a device no longer sends data

![Channels in openHAB](doc/sitemap.png)

## How It Works

```mermaid
flowchart LR
    OH["openHAB<br/>FreeAir binding"]
    CLOUD[("FreeAir Connect<br/>cloud")]
    DEV["freeAir device"]

    OH -- "HTTPS, every 10 min<br/>values, commands" --> CLOUD
    DEV -- "from time to time<br/>sends values, fetches commands" --> CLOUD
```

The binding only talks to the FreeAir Connect cloud, so it needs an internet connection. The device contacts the cloud on its own schedule, often 25 minutes or more apart. Two things follow from this:

- **Values** are as old as the last contact of the device, see `diagnostics#lastUpdated`.
- **Commands** reach the device at its next contact. This can take half an hour or longer, see [Control](#control).

## Requirements

- A freeAir 100 device that is registered at [FreeAir Connect](https://www.freeair-connect.de)
- The serial number of the device and its FreeAir Connect password (ASCII characters only)
- openHAB **5.2** or **5.3**

Version 1.2.0 or later is required. The cloud interface that older versions use has been switched off.

Tested with the firmware versions 2.9, 2.14 and 2.22.

> [!IMPORTANT]
> **openHAB in Docker:** firmware 2.14 and later uses AES-256 encryption. Set the environment variable `CRYPTO_POLICY=unlimited` for the openHAB container, otherwise the data can't be decrypted. Other installations with Java 21 need no setting.

## Installation

1. Download the latest `org.openhab.binding.freeair-*.jar` from the [Releases](../../releases/latest) page.
2. Copy it into the `addons` folder of your openHAB installation, e.g. `/usr/share/openhab/addons/` (Debian/Ubuntu package) or `$OPENHAB_ADDONS`.
3. openHAB loads it automatically. To check, run `bundle:list | grep -i freeair` in the openHAB console (`openhab-cli console`).

To update, replace the JAR with the new one.

The binding has its own version numbers (1.1.0, 1.2.0, …). They don't follow openHAB's version; the openHAB version you need is listed under [Requirements](#requirements).

> [!WARNING]
> **Updating from 1.1.0 or 1.0.0:** these JARs were named after the openHAB version (`…-5.0.0.jar` and `…-5.1.0.jar`). Delete the old file, otherwise two versions of the binding are installed. Your things and items stay unchanged.

## Setup

In openHAB, go to *Settings → Things → + → FreeAir Connect Binding → FreeAir Connect Device* and enter the serial number and the password. Add one thing for each device; there is no automatic discovery.

Or use a `.things` file, see [Full Example](#full-example).

## Configuration

### Device (`device`)

| Parameter | Default | Description |
|---|---|---|
| `serialNumber` | | Serial number of the device |
| `password` | | FreeAir Connect password of the device |
| `refreshInterval` | `600` | Seconds between two requests to the cloud, minimum 60 (advanced) |
| `maxDataAge` | `120` | The thing goes OFFLINE if the device has not sent data for this time in minutes. `0` turns the check off (advanced). |

The cloud keeps the last values if a device is switched off or has lost its connection. The thing is then OFFLINE, and the channels still show these last values.

If the cloud can't be reached, the binding tries again after 30 seconds and then at increasing intervals up to `refreshInterval`. After a rejected login it only tries again every hour, because the cloud may block the login after too many attempts. Changing the configuration starts a new attempt immediately.

Thing properties: `firmwareVersion`, `versionFa100`, `boardVersion`.

## Channels

### Temperature

| Channel | Type | Description |
|---|---|---|
| `temperature#tempOutdoor` | Number:Temperature | Outdoor air |
| `temperature#tempSupply` | Number:Temperature | Supply air |
| `temperature#tempExtract` | Number:Temperature | Extract air |
| `temperature#tempExhaust` | Number:Temperature | Exhaust air |
| `temperature#tempVirtSupExit` | Number:Temperature | Virtual supply exit |

### Humidity and Air Quality

| Channel | Type | Description |
|---|---|---|
| `humidity#humidityOutdoor` | Number:Dimensionless | Relative humidity of the outdoor air in % |
| `humidity#humidityExtract` | Number:Dimensionless | Relative humidity of the extract air in % |
| `airQuality#co2Extract` | Number:Dimensionless | CO2 in the extract air in ppm |
| `airQuality#airPressure` | Number:Pressure | Air pressure in hPa |

### Ventilation

| Channel | Type | Description |
|---|---|---|
| `ventilation#fanSpeed` | Number | Fan speed level, 0–10 |
| `ventilation#fanSpeedSupply` / `fanSpeedExtract` | Number | Speed of the supply and extract fan in rpm |
| `ventilation#airFlow` / `airFlowAvg` | Number:VolumetricFlowRate | Current and average air flow in m³/h |
| `ventilation#ventPosExtract` / `ventPosBath` / `ventPosSupply` / `ventPosBypass` | Number | Vent positions, 0–31 |

### Filter

| Channel | Type | Description |
|---|---|---|
| `filter#filterSupplyFull` / `filterExtractFull` | Switch | ON if the device reports a full filter |
| `filter#filterStatusSupply` / `filterStatusExtract` | Number | Filter status, 1–4 (see below) |
| `filter#filterStatusSupplyDescription` / `filterStatusExtractDescription` | String | Filter status as text |
| `filter#filterHours` | Number:Time | Operating hours of the filter |

| Filter status | Meaning | Share of the expected fan speed range |
|:---:|---|---|
| 1 | New | 0–40 % |
| 2 | Light | 40–70 % |
| 3 | Moderate | 70–95 % |
| 4 | Full | over 95 % |

The filter status is calculated from the fan speed. It is `UNDEF` while the fan is off or too slow. The two `Full` switches come from the device and are always available.

### Control

| Channel | Type | R/W | Description |
|---|---|---|---|
| `control#comfortLevel` | Number | RW | Comfort level, 1–5 |
| `control#operationMode` | String | RW | `comfort`, `sleep`, `turbo` or `turbo_cool` |
| `control#controlAuto` | String | R | What the automatic control is doing (see below) |

After a command, `comfortLevel` and `operationMode` show the new value until the device confirms it. They change back if the device still reports the old value 10 minutes after its next contact with the cloud, or if there is no confirmation within 2 hours.

`operationMode` can also show `service`, `test` or `manufacturer`. These modes can't be selected, and `comfortLevel` can't be changed while one of them is active.

| `controlAuto` | Meaning |
|---|---|
| `min_ventilation` | Minimum ventilation |
| `humidity_reduction_rel` / `humidity_reduction_abs` | Reduction of the relative or absolute humidity |
| `active_cooling` | Active cooling |
| `co2_reduction` | CO2 reduction |
| `water_insertion` | Water insertion |
| `outdoor_temp_lt_22_degc` | Outdoor temperature below −22 °C |
| `humidity_input` | Humidity input |

### Features

| Channel | Type | Description |
|---|---|---|
| `features#humidityReductionMode` | Switch | Humidity reduction is active |
| `features#summerCooling` | Switch | Summer cooling is active |
| `features#deicing` | Switch | Deicing is active |

### Diagnostics

| Channel | Type | Description |
|---|---|---|
| `diagnostics#errorState` | Number | Error code of the device |
| `diagnostics#errorText` | String | Description of the error, `OK` if there is none |
| `diagnostics#operatingHours` | Number:Time | Total operating hours |
| `diagnostics#rssi` | Number | Wi-Fi signal strength in dBm |
| `diagnostics#lastUpdated` | DateTime | When the device last sent data to the cloud |
| `diagnostics#lastFetched` | DateTime | When the binding last fetched data from the cloud |

### Efficiency

| Channel | Type | Description |
|---|---|---|
| `efficiency#energySavings` | Number:Power | Heating power recovered from the extract air, or cooling power kept in the building when it is warmer outside |
| `efficiency#heatRecovery` | Number:Dimensionless | Heat recovery in % |

If the extract and outdoor temperatures differ by less than 2 °C, the efficiency can't be calculated and the channels show 0 W and 100 %. `heatRecovery` also shows 100 % while there is no air flow.

## Full Example

`freeair.things`

```java
Thing freeair:device:livingroom "FreeAir Living Room" [ serialNumber="12345", password="MyPassword" ]
```

`freeair.items`

```java
// Temperature
Number:Temperature FreeAir_TempOutdoor "Outdoor Temperature [%.1f °C]" {channel="freeair:device:livingroom:temperature#tempOutdoor"}
Number:Temperature FreeAir_TempSupply "Supply Temperature [%.1f °C]" {channel="freeair:device:livingroom:temperature#tempSupply"}
Number:Temperature FreeAir_TempExtract "Extract Temperature [%.1f °C]" {channel="freeair:device:livingroom:temperature#tempExtract"}

// Humidity
Number:Dimensionless FreeAir_HumidityOutdoor "Outdoor Humidity [%.0f %%]" {channel="freeair:device:livingroom:humidity#humidityOutdoor"}
Number:Dimensionless FreeAir_HumidityExtract "Extract Humidity [%.0f %%]" {channel="freeair:device:livingroom:humidity#humidityExtract"}

// Air Quality
Number:Dimensionless FreeAir_CO2 "CO2 Level [%.0f ppm]" {channel="freeair:device:livingroom:airQuality#co2Extract"}
Number:Pressure FreeAir_Pressure "Air Pressure [%.0f hPa]" {channel="freeair:device:livingroom:airQuality#airPressure"}

// Fan
Number FreeAir_FanSpeed "Fan Speed Level [%d]" {channel="freeair:device:livingroom:ventilation#fanSpeed"}
Number FreeAir_FanSupplyRPM "Supply Fan [%.0f rpm]" {channel="freeair:device:livingroom:ventilation#fanSpeedSupply"}
Number FreeAir_FanExtractRPM "Extract Fan [%.0f rpm]" {channel="freeair:device:livingroom:ventilation#fanSpeedExtract"}

// Filter
Switch FreeAir_FilterSupplyFull "Supply Filter Full" {channel="freeair:device:livingroom:filter#filterSupplyFull"}
Switch FreeAir_FilterExtractFull "Extract Filter Full" {channel="freeair:device:livingroom:filter#filterExtractFull"}
Number FreeAir_FilterStatusSupply "Supply Filter Status [%s]" {channel="freeair:device:livingroom:filter#filterStatusSupply"}
Number FreeAir_FilterStatusExtract "Extract Filter Status [%s]" {channel="freeair:device:livingroom:filter#filterStatusExtract"}
String FreeAir_FilterSupplyDesc "Supply Filter [%s]" {channel="freeair:device:livingroom:filter#filterStatusSupplyDescription"}
String FreeAir_FilterExtractDesc "Extract Filter [%s]" {channel="freeair:device:livingroom:filter#filterStatusExtractDescription"}
Number:Time FreeAir_FilterHours "Filter Hours [%.0f h]" {channel="freeair:device:livingroom:filter#filterHours"}

// Control
Number FreeAir_ComfortLevel "Comfort Level [%d]" {channel="freeair:device:livingroom:control#comfortLevel"}
String FreeAir_OperationMode "Operation Mode [%s]" {channel="freeair:device:livingroom:control#operationMode"}

// Diagnostics
Number FreeAir_ErrorState "Error State [%d]" {channel="freeair:device:livingroom:diagnostics#errorState"}
String FreeAir_ErrorText "Error [%s]" {channel="freeair:device:livingroom:diagnostics#errorText"}
Number:Time FreeAir_OperatingHours "Operating Hours [%.0f h]" {channel="freeair:device:livingroom:diagnostics#operatingHours"}
Number FreeAir_RSSI "Signal Strength [%d dBm]" {channel="freeair:device:livingroom:diagnostics#rssi"}
DateTime FreeAir_LastUpdated "Last Cloud Update [%1$tY-%1$tm-%1$td %1$tH:%1$tM]" {channel="freeair:device:livingroom:diagnostics#lastUpdated"}
DateTime FreeAir_LastFetched "Last Fetch [%1$tY-%1$tm-%1$td %1$tH:%1$tM]" {channel="freeair:device:livingroom:diagnostics#lastFetched"}

// Efficiency
Number:Power FreeAir_EnergySavings "Energy Savings [%.0f W]" {channel="freeair:device:livingroom:efficiency#energySavings"}
Number:Dimensionless FreeAir_HeatRecovery "Heat Recovery [%.0f %%]" {channel="freeair:device:livingroom:efficiency#heatRecovery"}
```

`freeair.sitemap`

```java
sitemap freeair label="FreeAir Ventilation" {
    Frame label="Temperature" {
        Text item=FreeAir_TempOutdoor
        Text item=FreeAir_TempSupply
        Text item=FreeAir_TempExtract
    }
    Frame label="Humidity & Air Quality" {
        Text item=FreeAir_HumidityOutdoor
        Text item=FreeAir_HumidityExtract
        Text item=FreeAir_CO2
        Text item=FreeAir_Pressure
    }
    Frame label="Ventilation" {
        Text item=FreeAir_FanSpeed
        Text item=FreeAir_FanSupplyRPM
        Text item=FreeAir_FanExtractRPM
    }
    Frame label="Filter Status" {
        Text item=FreeAir_FilterSupplyFull
        Text item=FreeAir_FilterExtractFull
        Text item=FreeAir_FilterStatusSupply
        Text item=FreeAir_FilterStatusExtract
        Text item=FreeAir_FilterSupplyDesc
        Text item=FreeAir_FilterExtractDesc
        Text item=FreeAir_FilterHours
    }
    Frame label="Control" {
        Setpoint item=FreeAir_ComfortLevel minValue=1 maxValue=5 step=1
        Selection item=FreeAir_OperationMode mappings=["comfort"="Comfort", "sleep"="Sleep", "turbo"="Turbo", "turbo_cool"="Turbo Cool"]
    }
    Frame label="Diagnostics" {
        Text item=FreeAir_ErrorState
        Text item=FreeAir_ErrorText
        Text item=FreeAir_OperatingHours
        Text item=FreeAir_RSSI
        Text item=FreeAir_LastUpdated
        Text item=FreeAir_LastFetched
    }
    Frame label="Efficiency" {
        Text item=FreeAir_EnergySavings
        Text item=FreeAir_HeatRecovery
    }
}
```

## Troubleshooting

Turn on more logging in the openHAB console:

```text
log:set DEBUG org.openhab.binding.freeair
```

| Problem | What to check |
|---|---|
| OFFLINE, "Login failed" | Check the serial number and the password. Can you log in at [freeair-connect.de](https://www.freeair-connect.de)? |
| OFFLINE, "The device has not sent data to the cloud since …" | The cloud works, but the device has stopped sending. Is it switched on and connected to your Wi-Fi? |
| OFFLINE, "Failed to parse device data" | In Docker, set `CRYPTO_POLICY=unlimited` (see [Requirements](#requirements)). The log has the details. |
| OFFLINE, "Request … failed" | Can openHAB reach `https://www.freeair-connect.de`? |
| A command has no effect yet | The device fetches it at its next contact with the cloud, see [How It Works](#how-it-works) |
| `comfortLevel` can't be changed | Is the device in the mode `service`, `test` or `manufacturer`? The log has a warning then. |

### Console test

To check a device without openHAB, run this in the source folder. It logs in, fetches the current data once and prints all values. It doesn't send any commands.

```bash
mvn compile exec:java -Dexec.args="SERIAL PASSWORD"
```

## Known Limitations

- The cloud interface is undocumented. It was changed in 2026 and may change again.
- There is no local access, everything goes through the cloud.
- A command that the device hasn't confirmed yet is forgotten when openHAB restarts. The device still receives it, but the items show the old value until then.

## Building from Source

You need JDK 21 and Maven 3.9 or later.

```bash
./build.sh          # or: mvn clean package
```

The JAR is written to `target/`.

The JAR is built against openHAB 5.2 and also runs on 5.3, because the binding uses the JDK HTTP client instead of openHAB's Jetty (Jetty 9 in 5.2, Jetty 12 in 5.3). To check that the code still compiles and passes the tests against openHAB 5.3, run:

```bash
mvn -P openhab-5.3 clean verify
```

**Releasing:** push a tag such as `v1.2.0`. GitHub Actions then builds the JAR with that version and attaches it to a new release.

The changes of each version are listed in the [changelog](CHANGELOG.md).

## Contributing

Bug reports and pull requests are welcome. Please include the firmware version of your device, and remove your serial number and password from logs first.

## Credits and License

- The knowledge of the cloud interface and the data format comes from the official FreeAir Connect web app. The MIT-licensed Home Assistant integration [ha_freeair_connect](https://github.com/mampfes/ha_freeair_connect) helped to find the position of the signal strength.
- This binding is licensed under the [Eclipse Public License 2.0](LICENSE), like openHAB itself.
- bluMartin, freeAir and the freeAir logo belong to bluMartin GmbH. They are used here only to name the supported product.
