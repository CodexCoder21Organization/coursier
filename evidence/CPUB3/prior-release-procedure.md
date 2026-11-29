# Release inventory and procedure

OBSERVED — 46 Mill modules plus separate Java interface, all group io.get-coursier. Mill publishes binary, sources, javadoc and POM per module; workspace interface recipe publishes unshaded binary and POM.

- `io.get-coursier:coursier-archive-cache_2.12:2.1.31`
- `io.get-coursier:coursier-archive-cache_2.13:2.1.31`
- `io.get-coursier:fetch-js_sjs1_2.12:2.1.31`
- `io.get-coursier:fetch-js_sjs1_2.13:2.1.31`
- `io.get-coursier:coursier-cache_2.12:2.1.31`
- `io.get-coursier:coursier-cache_2.13:2.1.31`
- `io.get-coursier:cache-util:2.1.31`
- `io.get-coursier:coursier-cli_3:2.1.31`
- `io.get-coursier:cli-tests_3:2.1.31`
- `io.get-coursier:coursier-core_sjs1_2.12:2.1.31`
- `io.get-coursier:coursier-core_sjs1_2.13:2.1.31`
- `io.get-coursier:coursier-core_2.12:2.1.31`
- `io.get-coursier:coursier-core_2.13:2.1.31`
- `io.get-coursier:coursier_sjs1_2.12:2.1.31`
- `io.get-coursier:coursier_sjs1_2.13:2.1.31`
- `io.get-coursier:coursier_2.12:2.1.31`
- `io.get-coursier:coursier_2.13:2.1.31`
- `io.get-coursier:coursier-docker_3:2.1.31`
- `io.get-coursier:coursier-env_2.12:2.1.31`
- `io.get-coursier:coursier-env_2.13:2.1.31`
- `io.get-coursier:coursier-exec:2.1.31`
- `io.get-coursier:coursier-install_2.12:2.1.31`
- `io.get-coursier:coursier-install_2.13:2.1.31`
- `io.get-coursier:coursier-cats-interop_sjs1_2.12:2.1.31`
- `io.get-coursier:coursier-cats-interop_sjs1_2.13:2.1.31`
- `io.get-coursier:coursier-cats-interop_2.12:2.1.31`
- `io.get-coursier:coursier-cats-interop_2.13:2.1.31`
- `io.get-coursier:coursier-scalaz-interop_sjs1_2.12:2.1.31`
- `io.get-coursier:coursier-scalaz-interop_sjs1_2.13:2.1.31`
- `io.get-coursier:coursier-scalaz-interop_2.12:2.1.31`
- `io.get-coursier:coursier-scalaz-interop_2.13:2.1.31`
- `io.get-coursier:coursier-jvm_2.12:2.1.31`
- `io.get-coursier:coursier-jvm_2.13:2.1.31`
- `io.get-coursier:coursier-launcher_2.12:2.1.31`
- `io.get-coursier:coursier-launcher_2.13:2.1.31`
- `io.get-coursier:coursier-launcher-native_0.4_3:2.1.31`
- `io.get-coursier:coursier-paths:2.1.31`
- `io.get-coursier:coursier-proxy-setup:2.1.31`
- `io.get-coursier:coursier-sbt-maven-repository_sjs1_2.12:2.1.31`
- `io.get-coursier:coursier-sbt-maven-repository_sjs1_2.13:2.1.31`
- `io.get-coursier:coursier-sbt-maven-repository_2.12:2.1.31`
- `io.get-coursier:coursier-sbt-maven-repository_2.13:2.1.31`
- `io.get-coursier:coursier-util_sjs1_2.12:2.1.31`
- `io.get-coursier:coursier-util_sjs1_2.13:2.1.31`
- `io.get-coursier:coursier-util_2.12:2.1.31`
- `io.get-coursier:coursier-util_2.13:2.1.31`
- `io.get-coursier:interface:2.1.31`

OBSERVED — Fork main 1425cfa23949c92149694074db704b5c4004ff8e. Clean checkout, local annotated v2.1.31 exact tag, Mill 0.12.15 `--no-server -j1 __.publishM2Local --m2RepoPath <isolated repository>`. Interface from workspace recorded source d9800bd9fe099d63313acfad2a0102aeb49037cd: sbt packageBin + makePom, version 2.1.31, all io.get-coursier dependencies 2.1.31, identity pomPostProcess because packageBin is unshaded. Its custom ivyModule strips Scala module metadata, so explicitly name the runtime dependencies coursier_2.13 and coursier-jvm_2.13, with CrossVersion.disabled and version 2.1.31; use an sbt Maven resolver URL (cpub2-release at file:///.../artifacts/repository), not Resolver.file, which the Coursier backend ignores. Exact working commands are in interface-build.bash. No generated POM comment may conceal actual runtime dependencies.

OBSERVED — Before upload, all 47 POM and binary URLs must return 404. Use publisher 0.0.6 --artifact-dir per absolute coordinate directory --api-url https://api.kotlin.directory/upload --force. Authorization is the lane publish exception. Never upload 2.1.30. Download every published file and compare SHA-256. Resolve into fresh download directory and invoke a cache class through a compiled Java program.

OBSERVED — Procedure read from workspace README, AGENTS and buildmaven.bash; fork CoursierPublishModule and PublishLocalNoFluff. No source changes to fork. Exact published 2.1.30 source commit cannot be identified; candidate comparison is qualified.
