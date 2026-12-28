# JetBrains Marketplace listing

## First upload

Upload `build/distributions/jenkins-ci.zip` at <https://plugins.jetbrains.com/plugin/add>.

| Field | Value |
| --- | --- |
| Vendor | Manuel Mašlonka |
| License | MIT, `https://opensource.org/licenses/MIT` |
| Source code | `https://github.com/ManuelMaslonka/jenkins-ci` |
| Tags | Tools Integration, Build |
| Copyright | © 2026 Manuel Mašlonka |
| Documentation | `https://github.com/ManuelMaslonka/jenkins-ci#readme` |
| Bug tracker | `https://github.com/ManuelMaslonka/jenkins-ci/issues` |
| Channel | Stable (default) |

The name, the version and the description are read from `resources/META-INF/plugin.xml`.

## Getting Started

1. Open **Settings | Tools | Pipeline Desk for Jenkins** and enter the server address and your Jenkins user name.
2. Click **Create a Token in Jenkins**, add an API token in your Jenkins profile and paste it into **API token**.
3. Try **Test Connection** and confirm with **OK**.
4. Open **View | Tool Windows | Pipeline Desk for Jenkins**, choose a view, a job and a build.
5. Double-click a stage to read its log step by step, or start the job with **Build…**.

## Screenshots

Taken in a separate IntelliJ IDEA with made-up jobs. Job names, addresses and people from a real server must not be visible.

[Stage View](images/stage-view.png), [log of a stage](images/stage-log.png), [Timeline](images/timeline.png),
[Files](images/files.png), [Stage View, light theme](images/stage-view-light.png)
