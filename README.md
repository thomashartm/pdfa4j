# pdfa4j

Turns scans (TIFF, JPEG, PNG) into validated PDF/A-3 files. An embeddable Java library built on Apache PDFBox.

## Install

Needs Java 17 or newer. The library is not on Maven Central yet, so build it once:

```sh
./mvnw install -DskipTests
```

Then add it to your project:

```xml
<dependency>
  <groupId>org.pdfa4j</groupId>
  <artifactId>pdfa-validation-verapdf</artifactId>
  <version>0.1.0-SNAPSHOT</version>
</dependency>
```

## Use

```java
var archiver = PdfaArchiver.builder()
        .validator(new VeraPdfValidator())
        .build();

var request = ArchiveRequest.builder()
        .addPages(ImageSource.of(Path.of("scan.tif")))
        .build();

var result = archiver.archive(request);
try (var out = Files.newOutputStream(Path.of("archive.pdf"))) {
    result.writeTo(out);
}
```

- **Cloud storage or uploads:** pass a stream, `ImageSource.of("scan.tif", () -> openStream())`.
- **Searchable text:** add your OCR engine with `.ocrEngine(...)`. None is included.
- **Changes to the pages:** `result.actions()` lists them.
- **Not valid PDF/A-3:** `archive` throws a `PdfaComplianceException` and returns no file.

## Test

```sh
./mvnw verify
```

## Licence

[Apache 2.0](LICENSE)
