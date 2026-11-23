Готовый JAR
===========

Собран Maven 3.9.11 / OpenJDK 21.0.13 из исходников этого обновления, source/target Java 11. Все семь численных проверок пройдены.

Запуск из корня проекта: `java -Xmx2g -Djava.awt.headless=true -jar release/windmodel-2.0.0.jar cases/uslon-legacy45.properties`. Для повторного расчёта задайте новый каталог `output` в копии параметров.

Повторная сборка: `mvn package`.
