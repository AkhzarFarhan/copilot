/*
 * Honda Amaze (2013 1.2L i-VTEC) Smart Co-Pilot
 * Phase 0.2 & 0.3: Desk I2C CAT6 Harness Test + In-Car Crank Survival Test
 *
 * Wiring (Flat Shielded CAT6):
 *   GPIO 21 (SDA) -> Blue         -> OLED SDA + MPU-6050 SDA
 *   GPIO 22 (SCL) -> Orange       -> OLED SCL + MPU-6050 SCL
 *   3V3           -> White-Orange -> OLED VCC + MPU-6050 VCC
 *   GND           -> White-Blue   -> OLED GND + MPU-6050 GND (+ CAT6 Foil at ESP32 end ONLY)
 *
 * Required Libraries (Arduino Library Manager):
 *   - Adafruit SSD1306
 *   - Adafruit GFX Library
 */

#include <Wire.h>
#include <Adafruit_GFX.h>
#include <Adafruit_SSD1306.h>

#define I2C_SDA       21
#define I2C_SCL       22
#define OLED_ADDR     0x3C
#define MPU_ADDR      0x68
#define SCREEN_WIDTH  128
#define SCREEN_HEIGHT 64

Adafruit_SSD1306 display(SCREEN_WIDTH, SCREEN_HEIGHT, &Wire, -1);

bool oledOk = false;
bool mpuOk  = false;
uint32_t i2cErrors = 0;

bool initMPU6050() {
  Wire.beginTransmission(MPU_ADDR);
  Wire.write(0x6B); // PWR_MGMT_1 register
  Wire.write(0x00); // Wake up MPU-6050
  if (Wire.endTransmission() != 0) return false;

  // Set Accelerometer range to +/- 2g (16384 LSB/g)
  Wire.beginTransmission(MPU_ADDR);
  Wire.write(0x1C); // ACCEL_CONFIG
  Wire.write(0x00);
  return (Wire.endTransmission() == 0);
}

bool readMPUAccel(float &ax, float &ay, float &az) {
  Wire.beginTransmission(MPU_ADDR);
  Wire.write(0x3B); // ACCEL_XOUT_H
  if (Wire.endTransmission(false) != 0) return false;

  uint8_t received = Wire.requestFrom((uint16_t)MPU_ADDR, (uint8_t)6, true);
  if (received != 6) return false;

  int16_t rawX = (Wire.read() << 8) | Wire.read();
  int16_t rawY = (Wire.read() << 8) | Wire.read();
  int16_t rawZ = (Wire.read() << 8) | Wire.read();

  ax = rawX / 16384.0f;
  ay = rawY / 16384.0f;
  az = rawZ / 16384.0f;
  return true;
}

void scanI2CBus() {
  Serial.println(F("\n--- I2C Bus Scan (100 kHz) ---"));
  oledOk = false;
  mpuOk  = false;

  for (uint8_t addr = 1; addr < 127; addr++) {
    Wire.beginTransmission(addr);
    if (Wire.endTransmission() == 0) {
      Serial.print(F("Found device at 0x"));
      if (addr < 16) Serial.print('0');
      Serial.println(addr, HEX);
      if (addr == OLED_ADDR) oledOk = true;
      if (addr == MPU_ADDR)  mpuOk  = true;
    }
  }

  Serial.printf("OLED (0x3C): %s | MPU-6050 (0x68): %s\n",
                oledOk ? "OK" : "MISSING",
                mpuOk  ? "OK" : "MISSING");
}

void setup() {
  Serial.begin(115200);
  delay(200);

  // 100 kHz I2C for reliable signaling over 1.8m combined flat CAT6
  Wire.begin(I2C_SDA, I2C_SCL);
  Wire.setClock(100000);

  scanI2CBus();

  if (oledOk && display.begin(SSD1306_SWITCHCAPVCC, OLED_ADDR)) {
    display.clearDisplay();
    display.setTextColor(SSD1306_WHITE);
    display.setTextSize(1);
    display.setCursor(0, 0);
    display.println(F("Amaze Co-Pilot P0"));
    display.println(F("I2C 100kHz Ready"));
    display.display();
  } else {
    Serial.println(F("ERROR: OLED init failed at 0x3C!"));
  }

  if (mpuOk) {
    mpuOk = initMPU6050();
  }
  if (!mpuOk) {
    Serial.println(F("ERROR: MPU-6050 init failed at 0x68!"));
  }
}

void loop() {
  static uint32_t lastUpdateMs = 0;
  uint32_t now = millis();
  if (now - lastUpdateMs < 100) return; // 10 Hz refresh
  lastUpdateMs = now;

  float ax = 0, ay = 0, az = 0;
  bool readOk = readMPUAccel(ax, ay, az);
  if (!readOk) {
    i2cErrors++;
    // Attempt recovery if CAT6 cable wiggled or MPU reset
    initMPU6050();
  }

  float uptimeSec = now / 1000.0f;

  // Serial output for Stage 2 Desk Check
  Serial.printf("UP:%.1fs | MPU:%s | ERR:%lu | ax:%+.2fg ay:%+.2fg az:%+.2fg\n",
                uptimeSec, readOk ? "OK" : "FAIL", i2cErrors, ax, ay, az);

  // OLED output for Stage 2 Desk Check & Stage 3 Crank Survival Test
  if (oledOk) {
    display.clearDisplay();

    // Large uptime counter for Crank Survival Test
    display.setTextSize(2);
    display.setCursor(0, 0);
    display.printf("UP:%6.1fs", uptimeSec);

    display.setTextSize(1);
    display.setCursor(0, 22);
    display.printf("OLED:OK  MPU:%s", readOk ? "OK" : "ERR!");

    display.setCursor(0, 34);
    display.printf("I2C Errs: %lu", i2cErrors);

    display.setCursor(0, 46);
    display.printf("X:%+.2f  Y:%+.2f", ax, ay);

    display.setCursor(0, 56);
    display.printf("Z:%+.2fg (Flat ~+1.0)", az);

    display.display();
  }
}
