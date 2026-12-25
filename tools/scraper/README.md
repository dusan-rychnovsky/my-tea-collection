# My Tea Collection - Scraper

A helper application which automates scraping of product information from eshops of my favourite tea vendors.

## Usage

Supports the following modes of execution:

1) **SINGLE MODE**.  
    *Scrapes information about a single given tea.*

    ```
    sbt run [--format=<json|text>] <tea-url>
    ```

    Fetches and parses the given `tea-url` and prints information about the tea to `STDOUT` in either `json` (which is default) or plain `text` formatting.

    **Use case:**  
    Mostly for debugging and demonstration purposes.

2) **BATCH MODE**.  
    *Scrapes and stores information about all teas which are not saved locally.*

    ```
    sbt run --batch <root-dir>
    ```

    Looks for index file (`index.txt`) in the given `root-dir` to detect teas which are missing locally. Scrapes each of them and saves the details, including product images.

    **Use case:**  
    Keep registering new teas of interest in the index file. Point `root-dir` to `/teas/` and run in order for all newly registered teas to be automatically scraped and saved.

3) **INDEX MODE**.  
    *Scrapes the given "What's new" page to detect newly available teas.*

    ```
    sbt run --index <index-url> [--notify]
    ```

    Parses the given index page of a tea eshop and by comparing to locally stored previous state identifies teas which are newly added. When `notify` flag is used, sends email notifications to all registered email addresses about each new tea.

    **Use case:**  
    Run periodically to get notified when new teas are made available on the vendors eshop.

The following tea vendors are currently supported in various stages of completeness:
- Meetea,
- Mei Leaf.

## Deployment

TODO
