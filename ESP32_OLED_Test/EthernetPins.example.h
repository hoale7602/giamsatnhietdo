#pragma once
// ESP32 with LAN8720 RMII and reference clock driven from GPIO17.
// Check the board's PHY address, pinout, and reference clock direction.
#define THERMO_ETH_PHY_ADDR 0
#define THERMO_ETH_MDC 23
#define THERMO_ETH_MDIO 18
#define THERMO_ETH_POWER -1
#define THERMO_ETH_CLOCK ETH_CLOCK_GPIO17_OUT
// GPIO21/22 are used by RMII. Wire the OLED to the pins below on this build.
#define THERMO_OLED_SDA 32
#define THERMO_OLED_SCL 33
