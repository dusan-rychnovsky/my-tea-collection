package cz.dusanrychnovsky.myteacollection.scraper.modes.index

import cz.dusanrychnovsky.myteacollection.scraper.ScraperError
import cz.dusanrychnovsky.myteacollection.scraper.parse.parseHttpUrl

import zio.*
import zio.http.URL

import java.nio.channels.{FileChannel, OverlappingFileLockException}
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.{Files, NoSuchFileException, Path, StandardCopyOption, StandardOpenOption}

final case class StateError(path: Path, reason: String) extends ScraperError:
  def message: String = s"index state failure at '$path': $reason"

private def readSeenTeas(path: Path): IO[StateError, List[URL]] =
  ZIO.attemptBlocking(Files.readString(path, UTF_8))
    .catchSome { case _: NoSuchFileException => ZIO.succeed("") }
    .mapError(error => StateError(path, error.getMessage))
    .flatMap { content =>
      ZIO.fromEither {
        content.linesIterator.zipWithIndex
          .filter(_._1.trim.nonEmpty)
          .foldLeft[Either[StateError, List[URL]]](Right(Nil)) { (result, line) =>
            for
              urls <- result
              url <- parseHttpUrl(line._1.trim)
                .left.map(error => StateError(path, s"line ${line._2 + 1}: ${error.message}"))
            yield url :: urls
          }.map(_.reverse.distinct)
      }
    }

private def writeSeenTeas(path: Path, urls: List[URL]): IO[StateError, Unit] =
  ZIO.acquireReleaseWith(
    ZIO.attemptBlocking(Files.createTempFile(
      path.toAbsolutePath.getParent,
      ".scraper-seen-teas-",
      ".tmp"
    ))
      .mapError(error => StateError(path, error.getMessage))
  ) { staging =>
    ZIO.attemptBlocking(Files.deleteIfExists(staging))
      .mapError(error => StateError(staging, error.getMessage))
      .catchAll(error => Console.printLineError(s"state cleanup failed: ${error.message}").orDie)
      .unit
  } { staging =>
    for
      _ <- ZIO.attemptBlocking(
        Files.writeString(
          staging,
          urls.map(_.encode).mkString("", "\n", if urls.isEmpty then "" else "\n"),
          UTF_8
        )
      ).mapError(error => StateError(path, error.getMessage))
      _ <- ZIO.attemptBlocking(
        Files.move(
          staging,
          path,
          StandardCopyOption.ATOMIC_MOVE,
          StandardCopyOption.REPLACE_EXISTING
        )
      ).mapError(error => StateError(path, error.getMessage))
    yield ()
  }

private[index] def withSeenTeas[R, E, A](
  workDir: Path
)(
  use: (Set[URL], URL => IO[StateError, Unit]) => ZIO[R, E, A]
): ZIO[R, StateError | E, A] =
  val statePath = workDir.resolve(".scraper-seen-teas.txt")
  val lockPath  = workDir.resolve(".scraper-seen-teas.lock")
  ZIO.scoped {
    for
      channel <- ZIO.acquireRelease(
        ZIO.attemptBlocking(FileChannel.open(
          lockPath,
          StandardOpenOption.CREATE,
          StandardOpenOption.WRITE
        ))
          .mapError(error => StateError(lockPath, error.getMessage))
      )(channel => ZIO.attemptBlocking(channel.close()).orDie)
      _ <- ZIO.acquireRelease(
        ZIO.attemptBlocking(Option(channel.tryLock()))
          .catchSome { case _: OverlappingFileLockException => ZIO.succeed(None) }
          .mapError(error => StateError(lockPath, error.getMessage))
          .someOrFail(StateError(
            lockPath,
            "another index run is updating the history; retry later"
          ))
      )(lock => ZIO.attemptBlocking(lock.release()).orDie)
      seen     <- readSeenTeas(statePath)
      progress <- Ref.Synchronized.make((seen, false))
      checkpoint = (url: URL) =>
        progress.modifyZIO { case (processed, _) =>
          val updated = (processed :+ url).distinct
          writeSeenTeas(statePath, updated).as(((), (updated, true)))
        }
      result <- use(seen.toSet, checkpoint)
      saved  <- progress.get
      (processed, checkpointed) = saved
      _ <- writeSeenTeas(statePath, processed).unless(checkpointed)
    yield result
  }
