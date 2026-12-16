# Changelog

All notable changes to this project will be documented in this file.

The format is based on [Keep a Changelog](https://keepachangelog.com/en/1.1.0/) and this project adheres to [Semantic Versioning](https://semver.org/spec/v2.0.0.html).

## [Unreleased]

## [1.2.0] - Unreleased

### Fixed

- Use the new FreeAir Connect API. The old one has been switched off, so version 1.1.0 and older no longer receive any data.
- Log in again if the session has expired when a command is sent
- `comfortLevel` and `operationMode` no longer jump back to the old value after a command. They keep the new value until the device confirms it.
- A command no longer reverts a previous command that the device has not received yet
- A `comfortLevel` command no longer sends the service, test or manufacturer mode to the device. It is rejected while the device is in one of these modes.
- The first command after a start no longer overwrites the other setting with a default value
- One request serves all channels when openHAB starts, instead of one request per linked channel
- Stop the connection attempts when the Thing is disabled or removed
- `energySavings` and `heatRecovery` are now also calculated when it is warmer outside than inside. `energySavings` is then the cooling power kept in the building. Before, the binding reported 0 W and 100 %.
- `energySavings` and `heatRecovery` are no longer rounded up by up to one unit, which could result in 101 % heat recovery
- `rssi` is read from the correct position on devices with AES-256 firmware
- Filter status and filter description change to `UNDEF` when the status cannot be determined, instead of keeping the last value
- `lastUpdated` is correct if openHAB does not run in the German time zone, e.g. in a container that uses UTC
- Implausible data, e.g. after decryption with a wrong password, is rejected instead of being shown as random values
- Unexpected errors no longer stop the polling, the Thing goes `OFFLINE` instead

### Changed

- The Thing shows a configuration error if the login is rejected, and only tries again every hour. The cloud may block the login after too many attempts.
- If the cloud cannot be reached, the binding tries again after 30 seconds and then at increasing intervals up to `refreshInterval`
- openHAB 5.2 or 5.3 is required. openHAB 5.0 and 5.1 are no longer supported.
- The JAR has the version of the binding instead of the openHAB version, and one JAR runs on openHAB 5.2 and 5.3. Delete the old JAR (`…-5.0.0.jar` or `…-5.1.0.jar`) when you update.
- GitHub Actions builds and tests the JAR and attaches it to the release
- Revised documentation

### Added

- The Thing goes `OFFLINE` if the device has not sent data to the cloud for 2 hours. The time can be changed with the new parameter `maxDataAge`.
- Things that were created with the unreleased version 5.1.1 keep working without changes. Their channels `cloudTimestamp` and `lastUpdate` and the filter status as a text are still updated.
- Unit tests

## [1.1.0] - 2026-01-07

### Added

- Channel `errorText` with a readable description of the device error
- Channels `filterStatusSupplyDescription` and `filterStatusExtractDescription`
- Channels `lastUpdated` (last data sent by the device) and `lastFetched` (last request by the binding)
- Example sitemap with a screenshot

### Changed

- `filterStatusSupply` and `filterStatusExtract` use the scale 1 (new) to 4 (full) instead of 0 to 4. They are not updated while the fan is too slow to determine the status.
- The filter status is always 4 (full) if the device reports a full filter
- `airFlow` and `airFlowAvg` have the item type `Number:VolumetricFlowRate` instead of `Number`
- `rssi` has the item type `Number` instead of `Number:Power`
- `rssi` is read from the same position for all firmware versions. This is wrong for devices with AES-256 firmware and is corrected in 1.2.0.

## [1.0.0] - 2026-01-05

### Added

- Initial release of the FreeAir binding for openHAB
- Support for FreeAir Connect ventilation units via cloud API
- Manual configuration using FreeAir Connect serial number and password
- Channels for monitoring:
  - Temperature sensors (indoor, outdoor, supply, exhaust)
  - Humidity levels
  - Air quality (CO2, VOC)
  - Ventilation status and fan speeds
  - Filter status and remaining lifetime
  - Frost protection status
  - Service metrics and diagnostics
- Channels for control:
  - Ventilation mode selection
  - Fan speed adjustment
  - Boost mode activation
- AES-128/256 encryption support for secure API communication
- Documentation for Java Cryptography Extension (JCE) unlimited strength policy setup
