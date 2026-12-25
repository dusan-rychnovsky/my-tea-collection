package cz.dusanrychnovsky.myteacollection.scraper

import cz.dusanrychnovsky.myteacollection.scraper.render.OutputFormat
import cz.dusanrychnovsky.myteacollection.scraper.parse.parseHttpUrl

import zio.*
import zio.cli.{Args, BuiltInOption, CliConfig, Command, CommandDirective, Exists, HelpDoc, Options}
import zio.cli.{ValidationError, ValidationErrorType}
import zio.http.URL

import java.nio.file.Path

enum CliArgs:
  case SingleUrl(url: URL, format: OutputFormat)
  case Batch(rootDir: Path)
  case Index(url: URL, notificationsEnabled: Boolean)

enum CliResult:
  case Parsed(args: CliArgs)
  case Help(usage: String)

case class ArgError(reason: String, usage: String) extends ScraperError:
  def message: String = s"$reason\n\n$usage"

private val formatOption =
  Options
    .enumeration("format")("json" -> OutputFormat.Json, "text" -> OutputFormat.Text)
    .optional
    .??("Output format (default: json).")

private val batchOption =
  Options
    .directory("batch", Exists.Yes)
    .optional
    .??(
      "Scrape missing teas from this directory's index.txt into JSON files and download their images."
    )

private val indexOption =
  Options
    .text("index")
    .mapOrFail(raw =>
      parseHttpUrl(raw).left.map(error =>
        ValidationError(ValidationErrorType.InvalidValue, HelpDoc.p(error.message))
      )
    )
    .optional
    .??(
      "Print new teas as <name> <url>; remember seen URLs in the working directory."
    )

private val notifyOption =
  Options.boolean("notify")
    .??("Send one Gmail notification per new tea (requires --index).")

private val urlArgument =
  Args
    .text("url")
    .atMost(1)
    .mapOrFail { urls =>
      urls.headOption match
        case None => Right(None)
        case Some(raw) if raw.startsWith("-") =>
          Left(HelpDoc.p(s"unknown option '$raw'"))
        case Some(raw) =>
          URL.decode(raw)
            .map(Option(_))
            .left.map(error => HelpDoc.p(s"invalid URL '$raw': ${error.getMessage}"))
    }
    .??("Product URL from a supported e-shop.")

private val command =
  Command("scraper", formatOption ++ batchOption ++ indexOption ++ notifyOption, urlArgument)
    .withHelp("Scrape one product, a collection batch, or new tea URLs from a vendor index.")

private val usage =
  (HelpDoc.h1("Usage") + command.synopsis.helpDoc + command.helpDoc).toPlaintext()

def parseArgs(args: Chunk[String]): IO[ArgError, CliResult] =
  command
    .parse("scraper" :: args.toList, CliConfig.default.copy(caseSensitive = true))
    .mapError(error =>
      ArgError(
        if error.error.isEmpty then s"invalid arguments: ${error.validationErrorType}"
        else error.error.toPlaintext(),
        usage
      )
    )
    .flatMap {
      case CommandDirective.UserDefined(Nil, ((format, rootDir, indexUrl, notify), url)) =>
        (rootDir, indexUrl, url) match
          case (_, None, _) if notify =>
            ZIO.fail(ArgError("--notify requires --index <url>", usage))
          case (_, Some(_), _) if rootDir.nonEmpty || url.nonEmpty || format.nonEmpty =>
            ZIO.fail(ArgError(
              "--index cannot be combined with --batch, --format, or a product URL",
              usage
            ))
          case (None, Some(index), None) =>
            ZIO.succeed(CliResult.Parsed(CliArgs.Index(index, notify)))
          case (Some(root), None, None) if root.toString.isEmpty =>
            ZIO.fail(ArgError("missing root directory for --batch", usage))
          case (Some(root), None, None) if format.isEmpty =>
            ZIO.succeed(CliResult.Parsed(CliArgs.Batch(root)))
          case (Some(_), None, None) =>
            ZIO.fail(ArgError(
              "--format cannot be used with --batch; batch output is always JSON",
              usage
            ))
          case (Some(_), None, Some(_)) =>
            ZIO.fail(ArgError("choose either --batch <rootDir> or <url>, not both", usage))
          case (None, None, Some(productUrl)) =>
            ZIO.succeed(
              CliResult.Parsed(CliArgs.SingleUrl(productUrl, format.getOrElse(OutputFormat.Json)))
            )
          case (None, None, None) =>
            ZIO.fail(ArgError("missing <url>, --batch <rootDir>, or --index <url>", usage))
          case _ =>
            ZIO.fail(ArgError("choose exactly one scraping mode", usage))
      case CommandDirective.UserDefined(leftover, _) =>
        ZIO.fail(ArgError(s"unexpected arguments: ${leftover.mkString(" ")}", usage))
      case CommandDirective.BuiltIn(BuiltInOption.ShowHelp(_, _)) =>
        ZIO.succeed(CliResult.Help(usage))
      case CommandDirective.BuiltIn(_) =>
        ZIO.fail(ArgError("unsupported built-in option; use --help for usage", usage))
    }
