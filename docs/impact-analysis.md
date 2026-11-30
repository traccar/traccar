# Impact Analysis: Migrating JXLS 2.14.0 to 3.x

Baseline commit: `34d289e66` (upstream master, before any group changes).

## 1. Change request

Upgrade the Excel report library JXLS from 2.14.0 to 3.x to remove the vulnerabilities it brings in
(13 of the 63 Snyk findings, 3 of them high), without changing the Excel reports users download.

Maintenance type: **adaptive** (main), supported by preventive work (tests, CI scans) and perfective work
(wrapping JXLS behind `ReportUtils`).

## 2. Starting impact set: code that uses JXLS directly

Found with `git grep -n "org.jxls" -- src`:

![git grep org.jxls](impact-analysis/before_git-grep-jxls.png)

| # | File | JXLS usage |
|---|------|------------|
| 1 | `src/main/java/org/traccar/reports/common/ReportUtils.java` | Imports `Area`, `XlsCommentAreaBuilder`, `CellRef`, `Context`, `StandardFormulaProcessor`, `Transformer`, `PoiTransformer`, `TransformerFactory`. `initializeContext()` (line 169) returns a JXLS `Context`; `processTemplateWithSheets()` (line 185) runs the multi-sheet templates. |
| 2 | `src/main/java/org/traccar/reports/common/ExpressionEvaluatorFactory.java` | Implements `org.jxls.expression.ExpressionEvaluatorFactory` using `JexlExpressionEvaluator`. |
| 3 | `src/main/resources/META-INF/services/org.jxls.expression.ExpressionEvaluatorFactory` | Registers the class above with JXLS through Java's ServiceLoader. Not Java code, so it does not show up as a usage in the IDE. |
| 4 | `src/main/java/org/traccar/reports/DevicesReportProvider.java` | Imports and calls `JxlsHelper.getInstance().processTemplate(...)` (lines 74-75). |
| 5 | `src/main/java/org/traccar/reports/SummaryReportProvider.java` | Imports and calls `JxlsHelper.getInstance().processTemplate(...)` (lines 178-179). |

## 3. Hidden dependencies: providers that use JXLS without importing it

`git grep "org.jxls"` lists only 4 Java files, but **all 6 report providers depend on JXLS**. The other four hold
the JXLS `Context` type in a `var` and pass it back to `ReportUtils`, so no import is needed:

| Provider | Line | Code |
|----------|------|------|
| `EventsReportProvider` | 176, 184 | `var context = reportUtils.initializeContext(userId);` ... `reportUtils.processTemplateWithSheets(...)` |
| `RouteReportProvider` | 112, 117 | same pattern |
| `StopsReportProvider` | 95, 100 | same pattern |
| `TripsReportProvider` | 95, 100 | same pattern |

Every provider also calls `context.putVar(...)`, which is a JXLS `Context` method. If the `Context` API changes in
JXLS 3, all 6 providers break, even though a text search for the package name finds only 2 of them.

**Finding:** a keyword search gives a false negative here. This is the main reason the group wraps JXLS behind
`ReportUtils` (Denise) *before* migrating (Lo): after the wrapper, only `ReportUtils` holds a JXLS type.

## 4. Templates: risks that appear only at runtime

The 6 templates in `templates/export/*.xlsx` are zipped XML, so `git grep` cannot search them. They were unzipped
and scanned with a short script:

| Template | `jx:` commands | `util.hyperlink(...)` | `.format(...)` |
|----------|----------------|-----------------------|----------------|
| devices.xlsx | area, each (2) | 0 | 1 |
| events.xlsx | area, each (3) | 1 | 5 |
| route.xlsx | area, each (3) | 1 | 8 |
| stops.xlsx | area, each (3) | 1 | 12 |
| summary.xlsx | area, each (2) | 0 | 21 |
| trips.xlsx | area, each (3) | 2 | 26 |

- **`util.hyperlink(...)` is in 4 of the 6 templates** (events, route, stops, trips). JXLS 3 no longer
  injects `util` automatically.
- **`"".format(...)` appears 73 times** across all 6 templates. It works only because the custom
  `ExpressionEvaluatorFactory` allows the call.

Both fail silently: the build passes and the cell is just empty. Only the regression tests (Goh's
`ExcelExportTest`, Tan's `TemplateSmokeTest`) can catch them.

## 5. Ripple effect

| Component | Dependency type | Ripple level | Action | Risk |
|-----------|-----------------|--------------|--------|------|
| `ReportUtils`, `ExpressionEvaluatorFactory`, META-INF services file | Call (direct JXLS API) | 0 (SIS) | Modify | High |
| `DevicesReportProvider`, `SummaryReportProvider` | Call (`JxlsHelper`) | 1 | Modify (wrapper) | Medium |
| `Events`, `Route`, `Stops`, `TripsReportProvider` | Data (`Context` type via `var`) | 1 | Modify (wrapper) | Medium |
| 6 templates in `templates/export/` | Configuration (JXLS expressions) | 1 | Check, possibly modify | High, runtime only |
| `ReportResource` (`/api/reports/{route,events,summary,trips,stops,devices}/xlsx`, lines 162-356) | Call (runs the providers, returns `report.xlsx`) | 2 | Retest | High, visible to users |
| Scheduled report emails (`{type:xlsx\|mail}`) | Call | 2 | Retest | Medium |
| `build.gradle` lines 32-34, 52, 127-128 | Configuration | 0 | Modify | Medium |

## 6. Build configuration

![build.gradle lines 32-34](impact-analysis/before_build-gradle_32-34.png)
![build.gradle line 52](impact-analysis/before_build-gradle_52-53.png)
![build.gradle lines 82-83](impact-analysis/before_build-gradle_82-83.png)
![dependencyInsight jackson-core](impact-analysis/before_dependencyInsight.png)

- Line 52: `jxlsVersion = "2.14.0" // version 3 has breaking changes` pins the old version.
- Lines 32-34: `com.fasterxml.jackson.*` and `org.jxls` are excluded from `./gradlew dependencyUpdates`, so the
  outdated versions never appear as a warning.
- Lines 82-83: `jackson-core` is forced to 2.21.2 to fix one CVE, but that version has 2 critical
  vulnerabilities of its own. The override must be removed or updated after the migration.

## 7. Mitigation and merge order

1. Regression tests on JXLS 2 (Goh) and CI with coverage and Snyk (Poh).
2. Wrapper: move all JXLS types into `ReportUtils`, so providers pass plain data (Denise).
3. Migration to JXLS 3.x in `build.gradle`, `ReportUtils`, `ExpressionEvaluatorFactory` and the services file (Lo).
4. Cleanup: re-enable update checks for JXLS and Jackson, fix the Jackson override (Yong).

## 8. Estimate

- **Modify:** 8 Java files, 1 services file, `build.gradle`; check 6 templates.
- **Retest:** all 6 Excel exports through `/api/reports/*/xlsx`, plus the mail option.
- **Risk:** **high** before the wrapper (8 files, silent template failures); **medium** after it (one class
  changes, and the regression tests guard the output).
