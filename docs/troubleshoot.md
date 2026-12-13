# Отладка проблем с приложением

## Сбой приложения с kivymd 2.x

- Шаги отладки

```bash
adb logcat -c
adb logcat -b crash -v threadtime

adb shell getprop ro.build.version.release
adb shell getprop ro.product.manufacturer
adb shell getprop ro.product.model
```

- Проверить логи сервиса

```bash
adb shell ps | grep opensms

adb logcat --pid=1234 # change the pid as shown above
```
