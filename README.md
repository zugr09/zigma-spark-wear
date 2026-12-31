# Zigma Spark Wear ⌚🤖

**[English](#english)** | **[Русский](#русский)**

---

<p>
  <a href="https://github.com/zugr09/zigma-spark-Wear/releases/latest">
    <img src="https://img.shields.io/github/v/release/zugr09/zigma-spark-Wear?style=flat-square&color=success" alt="Release">
  </a>
  <a href="https://github.com/zugr09/zigma-spark-Wear/releases">
    <img src="https://img.shields.io/github/downloads/zugr09/zigma-spark-Wear/total?style=flat-square&color=blue" alt="Downloads">
  </a>
  <a href="https://github.com/zugr09/zigma-spark-Wear/blob/main/LICENSE">
    <img src="https://img.shields.io/badge/License-MIT-yellow.svg?style=flat-square" alt="License: MIT">
  </a>
  <img src="https://img.shields.io/badge/Platform-WearOS-3DDC84?style=flat-square&logo=android&logoColor=white" alt="Platform">
  <img src="https://img.shields.io/badge/Theme-OLED-000000?style=flat-square" alt="Theme">
</p>

### 🎮 [Live Demo / Интерактивный макет](https://zugr09.github.io/zigma-spark-wear/index.html)


## English

A minimalist **Wear OS** client for controlling robot vacuums running **Zigma Free** firmware (Redmond RV-R670S and compatible models), designed specifically for round OLED smartwatches like **OnePlus Watch 4**.

<img width="338" height="344" alt="image" src="https://github.com/user-attachments/assets/5805161d-625a-4fd7-af91-6d6f6a131bc7" />

### ✨ Features
* **True OLED Black (`#000000`):** Minimal battery drain and high contrast on round smartwatch displays.
* **Robot-Shaped UI:**
  * Large ergonomic **Start** dome and **Pause** / **Dock** buttons forming the vacuum silhouette.
  * **Dynamic Battery Arc & Lidar Indicator:** Smoothly shrinks as battery drains and changes color (`> 30%` green, `30%–15%` yellow, `< 15%` red).
  * **Live Connection Status:** Bottom arc and status pill (`● Online` / `● Sleep` / `● Offline`).
* **Automatic LAN Discovery:** Automatically scans your local Wi-Fi subnet on port `8765` on first launch to find the vacuum.
* **Remote Access Support:** Tap the bottom status pill to view the current IP/port, enter a custom domain (KeenDNS / HTTPS), or save your web panel password for auto-login.

### 📲 Installation on Wear OS
1. Download the latest **`zigma-spark-wear.apk`** from the [Releases](../../releases) page.
2. Enable **ADB Debugging (over Wi-Fi)** in Developer Options on your watch.
3. Install the APK from your PC (`adb install zigma-spark-wear.apk`) or from your Android phone using *Wear Installer 2*, *Bugjaeger*, or *Easy Fire Tools*.

### 🔗 Related Projects
* Android Smartphone App: [zigma-spark-free-app]([https://github.com](https://github.com/zugr09/zigma-spark-wear)
* Robot Firmware: [zigma-spark-980-free]([https://github.com](https://github.com/bultza/zigma-spark-980-free)

### 📄 License
Distributed under the [MIT License](LICENSE).

---

## Русский

Клиент управления роботом-пылесосом на прошивке **Zigma Spark Free** (Redmond RV-R670S и совместимые модели) для умных часов на базе **Wear OS** (OnePlus Watch 4 и другие).

<img width="338" height="344" alt="image" src="https://github.com/user-attachments/assets/5805161d-625a-4fd7-af91-6d6f6a131bc7" />

### ✨ Особенности
* **Настоящая OLED-тема (`#000000`):** минимальный расход батареи и высокая контрастность на круглом экране часов.
* **Визуальный силуэт робота:**
  * Крупный купол **«Старт»** и кнопки **«Пауза»** / **«На базу»** в форме корпуса пылесоса.
  * **Динамическая дуга заряда и индикатор лидара:** плавно уменьшаются по мере разряда и меняют цвет (`> 30%` — зелёный, `30%–15%` — жёлтый, `< 15%` — красный).
  * **Живой статус связи:** нижняя дуга и капсула статуса (`● В сети` / `● Сон` / `● Нет связи`).
* **Автопоиск в локальной сети:** при первом запуске приложение само сканирует Wi-Fi сеть по порту `8765` и находит пылесос.
* **Поддержка удалённого доступа:** возможность указать внешний домен (KeenDNS / HTTPS), порт и пароль веб-панели с автологином (открывается нажатием на нижнюю плашку статуса).

### 📲 Установка на часы (Wear OS)
1. Скачайте актуальный **`zigma-spark-wear.apk`** из раздела [Releases](../../releases).
2. Включите **Отладку по ADB (Wi-Fi)** в настройках разработчика на часах.
3. Установите APK с компьютера (`adb install zigma-spark-wear.apk`) или со смартфона через приложения *Wear Installer 2* / *Bugjaeger* / *Easy Fire Tools*.

### 🔗 Связанные проекты
* Версия для смартфонов Android: [zigma-spark-free-app]([https://github.com](https://github.com/zugr09/zigma-spark-wear)
* Прошивка робота: [zigma-spark-980-free](https://github.com/bultza/zigma-spark-980-free)

### 📄 Лицензия
Проект распространяется под лицензией [MIT](LICENSE).
