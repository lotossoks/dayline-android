# Проверка Dayline 2

~~~sh
./scripts/test-breaks.sh
./gradlew :app:assembleDebug :app:assembleDebugAndroidTest :app:lintDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
adb install -r app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
adb shell am instrument -w app.dayline.test/app.dayline.DaylineInstrumentation
~~~

Room-тест создаёт две временные базы. Он проверяет перенос с 1.3, завершение нескольких таймеров, исходные пересечения, быстрое переключение, повторное действие виджета, закрытие дня, черновики и отметку доставки события в календарь. Проверки экспорта читают фактический ACTION_SEND и тело запроса Google Docs, включая UTF-16 и повтор доставки.

На отдельном разблокированном эмуляторе с Launcher3 можно проверить реальный Calendar Provider, жест отсрочки и работу виджета через системный launcher. Эти режимы добавляют тестовые события в журнал установленного приложения.

~~~sh
adb shell pm grant app.dayline android.permission.READ_CALENDAR
adb shell pm grant app.dayline android.permission.WRITE_CALENDAR
adb shell pm grant app.dayline android.permission.POST_NOTIFICATIONS
adb shell am instrument -w -e calendar true -e slider true -e smoke true app.dayline.test/app.dayline.DaylineInstrumentation
~~~

Для проверки передачи в настоящий Google Keep установите Keep и сохраните новый дневной список. Для проверки облачной доставки Календаря и дозаписи Google Docs потребуется тестовый Google-аккаунт и зарегистрированная подпись APK. Добавьте две темы и проверьте их порядок в одном документе, затем повторите синхронизацию.
