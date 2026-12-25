ThisBuild / scalaVersion := "3.8.3"
ThisBuild / version      := "0.1.0-SNAPSHOT"

lazy val root = (project in file("."))
  .settings(
    name                       := "scraper",
    assembly / mainClass       := Some("cz.dusanrychnovsky.myteacollection.scraper.Main"),
    assembly / assemblyJarName := "tea-scraper.jar",
    assembly / test            := (Test / test).value,
    assembly / assemblyMergeStrategy := {
      case PathList(parts @ _*) if parts.last == "module-info.class" => MergeStrategy.discard
      case "META-INF/io.netty.versions.properties"                   => MergeStrategy.concat
      case path => (assembly / assemblyMergeStrategy).value(path)
    },
    libraryDependencies ++= Seq(
      "dev.zio"          %% "zio"              % "2.1.22",
      "dev.zio"          %% "zio-cli"          % "0.7.4",
      "dev.zio"          %% "zio-http"         % "3.0.1",
      "dev.zio"          %% "zio-json"         % "0.7.45",
      "org.jsoup"         % "jsoup"            % "1.18.1",
      "org.eclipse.angus" % "angus-mail"       % "2.0.5",
      "dev.zio"          %% "zio-test"         % "2.1.22" % Test,
      "dev.zio"          %% "zio-test-sbt"     % "2.1.22" % Test,
      "dev.zio"          %% "zio-http-testkit" % "3.0.1"  % Test,
      ("com.icegreen"     % "greenmail"        % "2.1.18" % Test)
        .exclude("org.eclipse.angus", "jakarta.mail")
    ),
    testFrameworks += new TestFramework("zio.test.sbt.ZTestFramework")
  )
