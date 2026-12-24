
modbcum library

Light streaming DB access to use with web services.

You don't want your online system to hibernate, do you?

http://en.wikipedia.org/wiki/Hibernation:
"Hibernation is a state of inactivity and metabolic depression in animals, characterized by lower body temperature, slower breathing, and lower metabolic rate"

Download from Maven repository
https://nexus.ideaconsult.net/#nexus-search;quick~modbcum

## CI and snapshots

Pull requests run Maven verification without Nexus credentials. After an upstream
snapshot changes, use **Actions → Maven CI → Run workflow** on the desired branch
to rebuild against Nexus. Leave **Publish snapshots** unchecked for verification.

The `master` branch builds `1.1.0-SNAPSHOT`.

Use JDK 8 for packaging. The tests do not require a database.

```sh
mvn -U -f modbcum/pom.xml clean verify
```

### Publishing

An administrator must first restrict the `nexus-snapshots` environment to the
branches above and set its `NEXUS_USERNAME` and `NEXUS_PASSWORD` secrets for
snapshot uploads only. The repository variable `NEXUS_PUBLISH` controls publication.

- Unset or `disabled` permits verification only.
- `manual` enables publication through **Run workflow** with **Publish snapshots** checked.
- `automatic` also publishes successful pushes to `master`.

Publication rebuilds the verified commit on a fresh runner and skips test execution
while retaining test JARs. It rejects superseded revisions. Maven uploads can fail
partway through, so inspect Nexus before retrying. Keep only one CI publisher
active for each snapshot version.
