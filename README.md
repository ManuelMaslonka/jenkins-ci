# Pipeline Desk for Jenkins

IntelliJ IDEA plugin that works with a Jenkins® server in a tool window: jobs, builds, the Stage View, a timeline, logs, tests,
reports and artifacts. It is written in Java and needs the Jenkins plugin *Pipeline: REST API*, which is part of
*Pipeline: Stage View*.

## Log in

1. Open **Settings | Tools | Pipeline Desk for Jenkins**. The tool window links there too as long as no server is set.
2. Enter the server address and your Jenkins user name.
3. **Create a Token in Jenkins** opens the security page of your profile in the browser. Add a new API token there and copy it.
4. Paste it into **API token**, try **Test Connection** and confirm with **OK**.

This is done once for all projects. The token is kept in the password store of the IDE and is only sent to that server.
You can do in the IDE exactly what your Jenkins account may do. A token is taken back on the same page in Jenkins.

## Find your way

The **Pipeline Desk for Jenkins** tool window at the bottom reads from left to right:

1. **Jobs** of a view, each with the state of its last build. The menu **···** chooses another view. Folders and multibranch projects
   open to their jobs and branches. Type above the list to find a job. Jobs are grouped by what they are for, which is read from
   words in their name, such as `build`, `deploy`, `release` or `qa`. When all of them are of one kind, there are no groups.
2. **Run history** of the selected job, the newest build is selected. Filter by branch and status. The branch comes from a parameter
   of the build named like `branch`; without one the row says who started it.
3. **The selected build**: its duration, finished stages and result, and in tabs
   - **Timeline**: the stages of the build on a common time axis. A click (or → and ←) opens the steps, a double-click or
     Enter opens the log. The end of the log is below.
   - **Stages**: the last builds as rows and their stages as columns, with average times. A click selects the build,
     a double-click on a stage opens its log with a list of its steps; a click on a step jumps to it.
   - **Logs** of the stage or step selected in the timeline, or else of the whole build.
   - **Artifacts**: the published reports (Playwright, Monocart, …), the artifacts and the other pages of the build. Reports and pages
     open in a tab, already logged in. Reports and artifacts can be downloaded.
   - **Graph**: the stages as boxes, the ones that ran at the same time below each other. Jenkins only tells the times of the
     stages, so the lines are drawn from those. A double-click or Enter opens the log.
   - **Tests**: the failed tests with their messages.
   - **Info**: who started the build, its parameters and changes.

The toolbar at the top:

- **Run** starts the job with its parameters, **Rerun** fills in those of the selected build. The started build is
  followed: a notification says when it waits for input and how it ended.
- **Stop**, **Refresh**, and **Logs** of the whole build (or a double-click on the build).
- **Open in browser** shows the selected build in Jenkins. The page of the job, for everything else such as Configure, is in the menu **···**.

A pipeline that waits for input shows a yellow bar with **Answer…** and **Abort**. A running log is followed.

## Build

```bash
./build.sh
```

Runs the tests and the JetBrains plugin verifier. The plugin is in `build/distributions/jenkins-ci.zip`;
install it with **Settings | Plugins | ⚙ | Install Plugin from Disk…**. It needs IntelliJ IDEA 2026.3.

`LiveServerTest` reads a real server and is skipped unless the variables named in it are set. It only sends GET requests.

## Release

The repository needs the branches `develop` and `master`.

1. The first version is [uploaded by hand](https://plugins.jetbrains.com/plugin/add). What to fill in is in
   [docs/marketplace.md](docs/marketplace.md).
2. For later versions, add a [Marketplace token](https://plugins.jetbrains.com/author/me/tokens) to the repository as the
   GitHub Actions secret `JETBRAINS_MARKETPLACE_TOKEN`.
3. Describe the changes in `<change-notes>` of `plugin.xml`; Marketplace shows them as *What's New*.
4. Run **Actions | Release Pipeline Desk for Jenkins** and choose `patch`, `minor` or `major`, or `current` to
   keep the version that is already in `plugin.xml`. It merges `develop` into `master`,
   sets the version in `plugin.xml`, tests that commit, tags it and sends the ZIP to Marketplace, where JetBrains reviews it.

Never change the plugin ID `com.maslonka.jenkins-ci` after the first upload: Marketplace finds the plugin by it.

## License

[MIT](LICENSE). This is an independent project, not affiliated with or endorsed by the Jenkins project.
Jenkins® is a registered trademark of LF Charities Inc.
