# Legolas: поиск ошибок частичных отказов по состояниям системы

**Проектное задание:** [Legolas: поиск ошибок частичных отказов по состояниям системы](https://distsys.ru/osukhoroslov/nis2/src/branch/main/projects/team-11.md)

## Участники

- Линьков Иван
- Разухин Александр
- ~~Хамзин Рамиль~~ -- участвовать в проекте не сможет. (отчислен)

## Сокращённый запуск

Требования к хосту:

- Возможность выделить контейнеру примерно 4 CPU и 8 GiB RAM.
- Linux x86-64 и Bash.
- Docker.
- Доступ в интернет.
- Достаточный запас свободного диска под образ, кэш сборки и результаты, 10 Гигабайт.

Из корня репозитория:

```bash
DOCKER_BUILD_NETWORK=host bash scripts/checkpoint-1/docker.sh build # собрать образ
bash scripts/checkpoint-1/reproduce.sh # воспроизвести сценарий КТ-1
```

Результаты сохраняются в каталоге `.local/reproductions/`. Описание технических проверок и полученные результаты приведены в [отчёте КТ-1](nis/checkpoints/01.md).

## Сквозной запуск КТ-2

Из корня репозитория соберите образ и запустите серию с собственной нагрузкой и политикой `RoundRobinStateOp`:

**На Linux:**

```bash
docker build --platform linux/amd64 --network host -t nis2-legolas:scenario .
mkdir -p results
docker run --rm --init --platform linux/amd64 --network none \
  --hostname legolas --add-host legolas:127.0.0.1 \
  --user "$(id -u):$(id -g)" -v "$PWD/results:/results" \
  -v "$PWD/scripts/scenario/configs/round-robin.json:/scenario.json:ro" \
  --entrypoint bash nis2-legolas:scenario scripts/scenario/run.sh --config /scenario.json
```

**На mac:**

Для Colima с отдельным профилем используйте `docker --context colima-legolas build` и `docker --context colima-legolas run`. Строка `Results:` указывает каталог серии внутри контейнера. На хосте он находится в `results/round-robin_<UTC-метка>/`.

Подставьте метку из строки `Results:`, чтобы сверить факт инъекции, фазы и вердикт:

```bash
run='results/round-robin_<UTC-метка>'
for trial in "$run"/trials/*; do
  printf '\n%s\n' "$trial"
  grep -nF 'LegolasAgent injecting exception' "$trial"/initial/node-*/server_*.log || true
  cat "$trial"/phases_*.tsv "$trial"/verdict_*.json
done
```

Первая попытка собирает состояния. В следующих попытках инъекция зависит от того, встретится ли целевое состояние и разрешит ли её политика. В `client_*.jsonl` сохранены запросы и ответы клиентов. Пример с исполненной инъекцией и проверки чекера описаны в [отчёте КТ-2](nis/checkpoints/02.md). [Материалы прогона](evidence/checkpoint-2/) · [Параметры и форматы](scripts/scenario/README.md)

## Навигация

- [Описание проекта](nis/project.md)
- [План эксперимента](nis/experiment-plan.md)
- [Контрольная точка 1](nis/checkpoints/01.md)
- [Контрольная точка 2](nis/checkpoints/02.md)
- [Скрипты подготовки, запуска и обработки](scripts/)
- [Конфигурации, исходные журналы и обработанные таблицы](evidence/checkpoint-1/)
- [Версии исходников и контрольные суммы архивов](evidence/checkpoint-1/sources.json)
