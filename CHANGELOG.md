# Changelog

All notable changes to this project will be documented in this file.

The format is based on [Keep a Changelog](https://keepachangelog.com/en/1.1.0/) and this project adheres to [Semantic Versioning](https://semver.org/spec/v2.0.0.html).

## [Unreleased]

## [1.1.1] - Unreleased

### Fixed

- Use the new FreeAir Connect API. The old one has been switched off, so version 1.1.0 and older no longer receive any data.
- Log in again if the session has expired when a command is sent
- `energySavings` and `heatRecovery` are now also calculated when it is warmer outside than inside. `energySavings` is then the cooling power kept in the building. Before, the binding reported 0 W and 100 %.
- `energySavings` and `heatRecovery` are no longer rounded up by up to one unit, which could result in 101 % heat recovery
- `rssi` is read from the correct position on devices with AES-256 firmware
- Filter status and filter description change to `UNDEF` when the status cannot be determined, instead of keeping the last value
- `lastUpdated` is correct if openHAB does not run in the German time zone, e.g. in a container that uses UTC
- Implausible data, e.g. after decryption with a wrong password, is rejected instead of being shown as random values
- Unexpected errors no longer stop the polling, the Thing goes `OFFLINE` instead

### Added

- The Thing goes `OFFLINE` if the device has not sent data to the cloud for 2 hours. The time can be changed with the new parameter `maxDataAge`.
- Unit tests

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
