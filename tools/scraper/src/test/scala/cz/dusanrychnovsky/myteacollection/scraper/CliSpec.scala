package cz.dusanrychnovsky.myteacollection.scraper

import cz.dusanrychnovsky.myteacollection.scraper.render.OutputFormat

import zio.*
import zio.http.URL
import zio.test.*

import java.nio.file.Paths

object CliSpec extends ZIOSpecDefault:

  private val rawUrl    = "https://meileaf.com/tea/tea-jtic/"
  private val sampleUrl = URL.decode(rawUrl).toOption.get

  def spec = suite("parseArgs")(
    test("decodes the URL and defaults to JSON") {
      parseArgs(Chunk(rawUrl)).map { parsed =>
        assertTrue(parsed == CliResult.Parsed(CliArgs.SingleUrl(sampleUrl, OutputFormat.Json)))
      }
    },
    test("accepts both option syntaxes before the URL") {
      ZIO.foreach(
        List(
          (Chunk("--format=json", rawUrl), OutputFormat.Json),
          (Chunk("--format", "json", rawUrl), OutputFormat.Json),
          (Chunk("--format=text", rawUrl), OutputFormat.Text),
          (Chunk("--format", "text", rawUrl), OutputFormat.Text)
        )
      ) { (input, expectedFormat) =>
        parseArgs(input).map { parsed =>
          assertTrue(parsed == CliResult.Parsed(CliArgs.SingleUrl(sampleUrl, expectedFormat)))
        }
      }.map(results => results.reduce(_ && _))
    },
    test("rejects format options after the URL") {
      ZIO.foreach(
        List(Chunk(rawUrl, "--format=json"), Chunk(rawUrl, "--format", "text"))
      ) { input =>
        parseArgs(input).flip.map { err =>
          assertTrue(
            err.reason.contains("unexpected arguments"),
            err.reason.contains("--format")
          )
        }
      }.map(results => results.reduce(_ && _))
    },
    test("reports the missing URL when args is empty") {
      parseArgs(Chunk.empty).flip.map { err =>
        assertTrue(err.reason.contains("<url>"))
      }
    },
    test("reports the missing URL when only the format is supplied") {
      parseArgs(Chunk("--format=json")).flip.map { err =>
        assertTrue(err.reason.contains("<url>"))
      }
    },
    test("reports an invalid URL") {
      parseArgs(Chunk("--format=text", "not a url")).flip.map { err =>
        assertTrue(err.reason.contains("invalid URL 'not a url'"))
      }
    },
    test("rejects unsupported formats instead of falling back") {
      parseArgs(Chunk("--format=xml", rawUrl)).flip.map { err =>
        assertTrue(err.reason.contains("json"), err.reason.contains("text"))
      }
    },
    test("rejects a missing or empty format value") {
      ZIO.foreach(
        List(
          Chunk("--format"),
          Chunk("--format=", rawUrl),
          Chunk("--format", "", rawUrl),
          Chunk("--format", "--other", rawUrl)
        )
      ) { input =>
        parseArgs(input).flip.map { err =>
          assertTrue(err.reason.nonEmpty)
        }
      }.map(results => results.reduce(_ && _))
    },
    test("rejects duplicate format options") {
      ZIO.foreach(
        List(
          Chunk("--format=json", "--format", "text", rawUrl),
          Chunk("--format=json", "--format=text", rawUrl)
        )
      ) { input =>
        parseArgs(input).flip.map { err =>
          assertTrue(err.reason.nonEmpty)
        }
      }.map(results => results.reduce(_ && _))
    },
    test("rejects unknown options and extra positional arguments") {
      for
        unknown <- parseArgs(Chunk(rawUrl, "--other")).flip
        before  <- parseArgs(Chunk("--other", rawUrl)).flip
        extra   <- parseArgs(Chunk(rawUrl, "https://example.com/x")).flip
      yield assertTrue(
        unknown.reason.contains("--other"),
        before.reason.contains("--other"),
        extra.reason.contains("https://example.com/x")
      )
    },
    test("rejects case-variant flags rather than silently selecting JSON") {
      ZIO.foreach(
        List(Chunk("--FORMAT=text", rawUrl), Chunk(rawUrl, "--FORMAT=text"))
      ) { input =>
        parseArgs(input).flip.map { err =>
          assertTrue(err.reason.contains("--FORMAT"))
        }
      }.map(results => results.reduce(_ && _))
    },
    test("accepts batch mode with either option syntax and relative or absolute paths") {
      val roots = List(Paths.get("."), Paths.get(".").toAbsolutePath)
      ZIO.foreach(roots) { root =>
        ZIO.foreach(List(Chunk("--batch", root.toString), Chunk(s"--batch=$root"))) { input =>
          parseArgs(input).map { parsed =>
            assertTrue(parsed == CliResult.Parsed(CliArgs.Batch(root)))
          }
        }.map(results => results.reduce(_ && _))
      }.map(results => results.reduce(_ && _))
    },
    test("rejects combining batch mode with a URL or output format") {
      ZIO.foreach(
        List(
          Chunk("--batch", ".", rawUrl),
          Chunk("--batch", ".", "--format=json"),
          Chunk("--format=text", "--batch=.")
        )
      ) { input =>
        parseArgs(input).flip.map { err =>
          assertTrue(err.reason.contains("--batch"))
        }
      }.map(results => results.reduce(_ && _))
    },
    test("rejects invalid batch arguments rather than selecting single-URL mode") {
      ZIO.foreach(
        List(
          Chunk("--batch"),
          Chunk("--batch="),
          Chunk("--batch", ""),
          Chunk("--batch", "nonexistent-scraper-root-24f05bf9"),
          Chunk("--batch=.", "--batch", "."),
          Chunk("--BATCH", "."),
          Chunk("--batch", ".", "--other"),
          Chunk("--batch", ".", rawUrl, rawUrl)
        )
      ) { input =>
        parseArgs(input).flip.map { err =>
          assertTrue(err.reason.nonEmpty)
        }
      }.map(results => results.reduce(_ && _))
    },
    test("accepts index mode with either option syntax and normalizes HTTP schemes and hosts") {
      val indexUrl = "https://store.meetea.cz/novinky/"
      ZIO.foreach(
        List(
          Chunk("--index", indexUrl),
          Chunk(s"--index=$indexUrl"),
          Chunk("--index", "HtTpS://STORE.MEETEA.CZ/novinky/"),
          Chunk("--index", "HTTPS://STORE.MEETEA.CZ:443/novinky/")
        )
      ) { input =>
        parseArgs(input).map { parsed =>
          assertTrue(parsed == CliResult.Parsed(CliArgs.Index(
            URL.decode(indexUrl).toOption.get,
            false
          )))
        }
      }.map(results => results.reduce(_ && _))
    },
    test("preserves explicit non-default ports and path/query casing in index URLs") {
      val expected = URL.decode("https://store.meetea.cz:8443/News/?Order=Newest").toOption.get
      parseArgs(Chunk("--index", "HtTpS://STORE.MEETEA.CZ:8443/News/?Order=Newest"))
        .map(parsed => assertTrue(parsed == CliResult.Parsed(CliArgs.Index(expected, false))))
    },
    test("enables email only when --notify accompanies index mode") {
      val indexUrl = "https://store.meetea.cz/novinky/"
      ZIO.foreach(
        List(Chunk("--index", indexUrl, "--notify"), Chunk("--notify", s"--index=$indexUrl"))
      ) { input =>
        parseArgs(input).map(parsed =>
          assertTrue(parsed == CliResult.Parsed(CliArgs.Index(
            URL.decode(indexUrl).toOption.get,
            true
          )))
        )
      }.map(_.reduce(_ && _))
    },
    test("rejects notifications without index mode and invalid notification flags") {
      ZIO.foreach(
        List(
          Chunk("--notify"),
          Chunk("--notify", rawUrl),
          Chunk("--batch=.", "--notify"),
          Chunk("--index", rawUrl, "--notify", "--notify"),
          Chunk("--index", rawUrl, "--NOTIFY")
        )
      ) { input =>
        parseArgs(input).flip.map(error => assertTrue(error.reason.nonEmpty))
      }.map(_.reduce(_ && _))
    },
    test("rejects combining index mode with other modes, a product URL, or a format") {
      val indexUrl = "https://store.meetea.cz/novinky/"
      ZIO.foreach(
        List(
          Chunk("--index", indexUrl, rawUrl),
          Chunk("--index", indexUrl, "--batch", "."),
          Chunk("--batch=.", s"--index=$indexUrl"),
          Chunk("--format=json", "--index", indexUrl),
          Chunk("--index", indexUrl, "--format=text")
        )
      ) { input =>
        parseArgs(input).flip.map(err => assertTrue(err.reason.contains("--index")))
      }.map(results => results.reduce(_ && _))
    },
    test("rejects missing, invalid, duplicate, or extra index arguments") {
      val indexUrl = "https://store.meetea.cz/novinky/"
      ZIO.foreach(
        List(
          Chunk("--index"),
          Chunk("--index="),
          Chunk("--index", ""),
          Chunk("--index", "/novinky/"),
          Chunk("--index", "ftp://store.meetea.cz/novinky/"),
          Chunk("--index", "https:///novinky/"),
          Chunk("--index", "not a url"),
          Chunk("--index", indexUrl, "--index", indexUrl),
          Chunk("--index", indexUrl, "--other"),
          Chunk("--INDEX", indexUrl),
          Chunk("--index", indexUrl, rawUrl, rawUrl)
        )
      ) { input =>
        parseArgs(input).flip.map(err => assertTrue(err.reason.nonEmpty))
      }.map(results => results.reduce(_ && _))
    },
    test("returns formatted usage for both help options without requiring a URL") {
      ZIO.foreach(List(Chunk("--help"), Chunk("-h"))) { input =>
        parseArgs(input).map { parsed =>
          assertTrue(parsed match
            case CliResult.Help(usage) =>
              usage.toLowerCase.contains("usage") &&
              usage.contains("scraper") &&
              usage.contains("--format") &&
              usage.contains("--batch") &&
              usage.contains("--index") &&
              usage.contains("--notify") &&
              usage.contains("index.txt") &&
              usage.contains("json") &&
              usage.contains("text") &&
              usage.contains("<url>")
            case _ => false
          )
        }
      }.map(results => results.reduce(_ && _))
    },
    test("includes the same generated usage in all argument errors without printing") {
      val invalidInputs = List(
        Chunk.empty,
        Chunk("--format=xml", rawUrl),
        Chunk("--format"),
        Chunk("--format=json", "--format=text", rawUrl),
        Chunk("--format=text", "not a url"),
        Chunk(rawUrl, "--other"),
        Chunk("--batch"),
        Chunk("--batch", ".", rawUrl),
        Chunk("--wizard")
      )
      for
        _         <- parseArgs(Chunk(rawUrl))
        help      <- parseArgs(Chunk("--help"))
        errors    <- ZIO.foreach(invalidInputs)(input => parseArgs(input).flip)
        output    <- TestConsole.output
        outputErr <- TestConsole.outputErr
      yield assertTrue(
        errors.forall(error =>
          help == CliResult.Help(error.usage) &&
            error.reason.nonEmpty &&
            error.message.contains(error.usage)
        ),
        output.isEmpty,
        outputErr.isEmpty
      )
    }
  )
