# Design comparison

Pairly uses the look of the system it runs on: Material 3 with your wallpaper colours on Android, and Mica with your Windows accent colour and a slim icon rail on Windows. These sheets show every main screen in light and dark side by side. They are generated from the screenshot tests by `tools/design-compare/compare.py`; CI regenerates them on every run (artifacts `design-comparison-android` and `design-comparison-windows`).

## Android

| Sheet | Shows |
| --- | --- |
| [android-00-overview.png](android-00-overview.png) | Home, Remote and Settings, light and dark |
| [android-01-home-busy.png](android-01-home-busy.png) | Home, connected |
| [android-02-remote.png](android-02-remote.png) | Remote |
| [android-03-onboarding-00-welcome.png](android-03-onboarding-00-welcome.png) | Setup: welcome |
| [android-04-onboarding-04-powermode.png](android-04-onboarding-04-powermode.png) | Setup: Power mode |
| [android-05-onboarding-05-permissions.png](android-05-onboarding-05-permissions.png) | Setup: permissions |
| [android-06-features.png](android-06-features.png) | Phone features |
| [android-07-continue-settings.png](android-07-continue-settings.png) | Continue settings |
| [android-08-connection-check.png](android-08-connection-check.png) | Connection check |
| [android-09-feature-blocked.png](android-09-feature-blocked.png) | The guide when Android blocks a permission ("restricted settings") |
| [android-10-settings.png](android-10-settings.png) | Settings |
| [android-20-languages-and-font-size.png](android-20-languages-and-font-size.png) | English, German, and German at 200% font size |

## Windows

| Sheet | Shows |
| --- | --- |
| [windows-home.png](windows-home.png) | Home, light and dark |
| [windows-settings.png](windows-settings.png) | Settings |
| [windows-messages.png](windows-messages.png) | Messages |

## Regenerate locally

```bash
cd src/android && ./gradlew :app:recordRoborazziDebug && cd ../..
python3 tools/design-compare/compare.py --android src/android/app/build/outputs/roborazzi --out docs/design-comparison
```

For Windows, run `Pairly.Windows.exe --render-screenshots <folder>` on Windows and pass `--windows <folder>`.
