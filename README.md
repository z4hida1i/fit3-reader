# Fit3 Reader

Fit3 Reader is a free, open-source document and ebook reader for the **Samsung Galaxy Fit3** (Galaxy Fit 3, SM-R390). It opens PDF, EPUB, DOCX, TXT, notes and pictures. Share a file from your Android phone, then read it on the band, even when the phone is away.

It is a community app: the band must already run the unofficial app hub from fit3-toolkit or Fit3-Workbench. It does not work on a stock Galaxy Fit3.

![Reader on the band](docs/band.png)

*Drawn by the band app's own code in the PC simulator, with stand-in fonts.*

## Download

Get both files from [Releases](../../releases): `Reader-x.y.f3x` for the band and `Fit3-Reader-x.y.apk` for the phone.

## You need

- A Galaxy Fit3 (SM-R390) on firmware **R390XXU0AZA3** that already runs the app hub from [fit3-toolkit](https://github.com/yksen/fit3-toolkit) or a compatible firmware such as [Fit3-Workbench](https://github.com/gustavollps/Fit3-Workbench). Reader does not flash anything itself.
- A phone with Android 10 or newer. Readable text from PDFs needs Android 15; older phones send PDF pages as pictures.

## Install

1. Install `Reader-x.y.f3x` in one of two ways:
   - **Fit 3 Companion:** *Band > Band apps > Add custom app from a .f3x*. Type the version from the file name.
   - **fit3-toolkit phone app:** the *Apps* tab.
2. Open **Reader** on the band once. This creates its folder.
3. Install the APK and allow **Nearby devices**.
4. In any app choose **Share > Send to band**, or open Fit3 Reader and choose files. Start with something short.

**To update,** install the new files over the old ones. Documents and settings stay.

Let other apps finish their transfers first: the band serves one at a time.

## What it reads

| Kind | Files |
|---|---|
| Text | TXT, Markdown, CSV, HTML, pasted or shared text |
| Documents | PDF, DOCX, PPTX, XLSX, ODT, EPUB |
| Scans | PDF pages as pictures, cleaned and zoomable, up to 500 pages |
| Pictures | JPEG, PNG, WebP, HEIC and others; long screenshots become several pages |

The phone draws the letters, so Urdu, Arabic and any other language your phone can show works.

## On the band

| Do this | To |
|---|---|
| Swipe up or left, or tap the right edge | Next page |
| Swipe down, or tap the left edge | Previous page |
| Tap the middle | Show page number and zoom buttons |
| Hold **<** or **>** | Run quickly through the pages |
| Slide along the page number | Jump anywhere in the document |
| Double tap | Zoom in or out, then drag to move |
| Long press | Dark or light page |
| Swipe right | Back to the list |
| Long press a document in the list | Delete it |

Each document opens where you stopped.

## Scanned books

A PDF made of page pictures needs no OCR. Reader keeps it as one document, up to 500 pages. Settings on the phone:

- **PDF files:** *Exact pages* keeps every page as it looks. *Readable text* does the same by itself when a PDF has no text in it.
- **Scanned pages:** *Clean up* turns grey or yellow paper white and the writing darker. *Leave as they are* keeps the page's own shades, for photos and drawings.
- **Storage:** 80 MB for a long book.

Keep the band close until the phone says it is done. If the connection breaks for a moment, the transfer continues by itself.

## Storage

Scroll below the list on the band to see what your documents take, what everything else takes, and what is free. Uninstalling Reader does **not** delete its documents, so remove them first, then leave the list open until *Looking for leftovers* is gone. If you already uninstalled it, install it again and do the same.

You choose a limit of 20, 40 or 80 MB. When it is full, the documents you opened longest ago go first. Pinned ones stay. At most 20 documents.

A page of text takes about 5 to 10 KB. A dense scanned page takes about 100 to 200 KB. Transfers are slow (fit3-toolkit measured 58 to 70 KB/s), so allow several minutes for a large scan.

## Privacy

The phone app has no internet permission, no ads and no tracking. Documents are not encrypted on the band, so anyone holding it can read them.

## Status and limits

- 1.1 works on one real Fit3 with R390XXU0AZA3. The changes since then are tested in a PC simulator and an Android emulator, not yet on a real band.
- This is unofficial software running without a sandbox on modified firmware. Use it at your own risk.
- If a transfer stops for good, press *Refresh* on the phone and open Reader on the band: the half-sent document is removed and its space freed. If the next transfer fails too, restart the band.
- Text size is chosen on the phone before sending. The band can only zoom.
- Not supported: old `.doc`, `.xls` and `.ppt` files, PDFs with a password, files over 60 MB.
- Photos inside a cleaned scan lose some light tones. Choose *Leave as they are* for those.

Ideas for later: automatic page turning, bookmarks and chapters. Reports and requests are welcome in [Issues](../../issues); please include your firmware version and phone.

## Questions

**Can the Galaxy Fit3 read PDF or EPUB files?** Not as sold. With the app hub from fit3-toolkit or Fit3-Workbench and this app, yes.

**Can I read without the phone?** Yes. Documents are stored on the band.

**Is it in the Galaxy Store or Google Play?** No. Download it only from [Releases](https://github.com/z4hida1i/fit3-reader/releases).

**Does it work on other bands?** No, only on the Galaxy Fit3 (SM-R390) with firmware R390XXU0AZA3.

## Build and test

Needs Python 3 with Pillow, a JDK, Node.js, and the Android SDK with build-tools 36.0.0, platform 36 and an NDK. Only tried on Windows.

```
python tools/build_band.py     # build/Reader.f3x
python tools/build_phone.py    # build/Fit3-Reader.apk, signed with your own new key
python tools/test.py           # both apps against a simulated band
```

The file format is described at the top of [band/reader.c](band/reader.c).

## More for the Galaxy Fit3

[Ask AI](https://github.com/z4hida1i/fit3-ask-ai): type, swipe or handwrite a question on the band and read the AI's answer there.

## Credits

Built on [fit3-toolkit](https://github.com/yksen/fit3-toolkit) by yksen and ideas from [Fit3-Workbench](https://github.com/gustavollps/Fit3-Workbench). JPEG decoding by ChaN's TJpgDec.

Apache-2.0, see [LICENSE](LICENSE) and [NOTICE](NOTICE). Not affiliated with or endorsed by Samsung.
