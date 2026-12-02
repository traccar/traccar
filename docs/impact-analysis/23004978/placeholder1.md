# Impact Analysis — CR: Reject duplicate device names per user on create and rename

**Student:** Tiew Yi Xu · **Matric No.:** 23004978 · **Branch:** `assignment_Tiew_Yi_Xu` · **Repository:** traccar (fork)

## A1. Describe and classify the CR

**Change Request:** When a user creates a device (POST _/api/devices) or renames one (PUT /api/devices/{id}), the server must reject the request if that same user already has another device with the same name, and return a clear error message (for example HTTP 400: A device named "Truck 1" already exists).

**Current behaviour (evidence):** duplicate names are accepted. tc_devices.name is only nullable="false", while uniqueid is unique="true" (schema/changelog-4.0-clean.xml:126-131). BaseObjectResource.add() and update() (src/main/java/org/traccar/api/BaseObjectResource.java:80-135) do no name check.

**Classification: Perfective (ISO/IEC 14764).**
This is not corrective, because no fault is being fixed: the system deliberately allows duplicate names and only uniqueId is designed to be unique, not adaptive because nothing in the environment (OS, database, protocol) has changed, it is **perfective** because it adds a new business rule that improves usability, if two devices called the same name, for example, "Truck 1", it will be hard to tell them apart in the device list, in reports and in notifications.

---

## A2. Position impact analysis in the maintenance process

Using ISO/IEC 14764, impact analysis happens in the "Problem and Modification Analysis" activity. 

**Input**:

- The validated and classified CR.

- The system's available documentation: openapi.yaml (REST contract for /devices), README.md, and the Liquibase schema in schema/. 

- The source code and its git history 

- The current behaviour of the code

**Supported Decision** 

- Approval or rejection of the CR, based on the estimated size and risk.

- Which design option to implement. The analysis compares three options, which are an override in `DeviceResource`, a hook in the shared `BaseObjectResource` and a database unique constraint.

- The regression-test scope to pass on to the implementation and test phases

---

## A3. Define the impact sets

| Set | Definition | What it contains for this CR |
|---|---|---|
| **SIS** – Starting Impact Set | The set of components that is assumed to be impacted by the CR initially | DeviceResource.add(), update(), the new proposed function "DeviceResource.checkDuplicateName()" with its storage query, openapi.yaml, /devices, POST/PUT error description
| **CIS** – Candidate Impact Set | The set of components that is estimated to be impacted according to the findings of impact analysis approach | All the SIS items plus 19 components C1–C19: BaseObjectResource, PermissionsService, Storage/DatabaseStorage/MemoryStorage, Condition, ResourceErrorHandler, ApiResourceConfig, the permission tables, the web UI, and so on, refer to the later parts |
| **AIS** – Actual Impact Set | The components that are actually modified once the CR is implemented. For now it is predicted. | Predicted: DeviceResource.java, openapi.yaml, new class "DeviceResourceTest.java". |
| **FPIS** – False Positive Impact Set | Components that were estimated to be impacted but turn out not to need changing, in other words, (CIS ∪ DIS) \ AIS. | Likely: UserResource, ConnectionManager.addUnknownDevice(), the report providers and notification templates, every "retest only" row that passes unchanged. |
| **DIS** – Discovered Impact Set | Components not in the CIS that are found to need changes during implementation. | Possible: MemoryStorage.checkCondition(), PermissionsResource|

---

## A4. Traceability versus dependency analysis

- Traceability analysis follows recorded links between software artifacts, in two directions:
  - Horizontal traceability links artifacts of different kinds across the life cycle: requirement → design → code → test. It answers "which design elements, code units and test cases implement requirement R?".
  - Vertical traceability links artifacts of the same kind within one work product: requirement → sub-requirement, design module → design module, or code unit → code unit.

  It works at the level of whole artifacts and only works if those artifacts and the links between them exist, for example a traceability matrix.

- Dependency analysis is a narrower, more detailed form of vertical analysis that works inside the source code only: call, data, control, inheritance and configuration dependencies between methods, fields and classes. It answers "if this method or field changes, which other code units can be affected?". It works directly on the code with tools such as call graphs and program dependency graphs, so it does not need any documentation.

The key difference: traceability analysis covers both horizontal and vertical links across all artifacts, but at a coarse grain. Dependency analysis covers only vertical links within the code, but at a fine grain.

I mainly rely on dependency analysis. Traccar, as a legacy open-source system, has no requirements specification, design document or traceability matrix. Its only artifacts above code level are README.md, openapi.yaml and commit messages, and there is no existing test for the REST resources. There is therefore no horizontal link from a requirement to its design, and no vertical link between requirements or design modules.

## B1. Identify the SIS

1. DeviceResource.add(Device) — src/main/java/org/traccar/api/resource/DeviceResource.java - Found by tracing from the user interface/API to the code: openapi.yaml:555 - documents POST /devices → class annotated @Path("devices") (DeviceResource.java:57) → inherited BaseObjectResource.add() (BaseObjectResource.java:80-99)

2. DeviceResource.update(Device) — same file as the last function - Found by tracing the same path as the last function: PUT /devices/{id} (openapi.yaml:644) → BaseObjectResource.update() (:101-135).

3. DeviceResource.checkDuplicateName(Device) — same file as the last function. Well this is a new function proposed to be added, this is "found" through proving something similar is absent currently, basically I ran a keyword search for the existing "per-user device" rule, "lookup", "match", "exist", "duplicate", "dupe", "contain" all used and apparently there are none.

4. openapi.yaml — /devices post and /devices/{id} put- This is found by reading the API contract while tracing the first and second candidates. Both operations already declare '400': Bad request, so only the description changes.

## B2. Dependency analysis with tools

I used three non-AI techniques plus an AI assistant as a fourth, cross-checked tool.

#### Tool 1 — jdeps


./gradlew compileJava
jdeps -verbose:class -filter:none build/classes/java/main > jdeps_all.txt


<img width="1440" height="133" alt="image" src="https://github.com/user-attachments/assets/a9f1e697-c4a1-40fd-96e1-b46434ec8cea" />

<img width="1458" height="640" alt="image" src="https://github.com/user-attachments/assets/d1ab7ce9-79f1-4c27-b1db-6024441364ce" />

<img width="1457" height="68" alt="image" src="https://github.com/user-attachments/assets/f8ce318f-e782-4aca-9229-f67b64fe121a" />

<img width="1463" height="270" alt="image" src="https://github.com/user-attachments/assets/213b9e03-74dc-4d03-8bb0-63afde787206" />

<img width="1456" height="227" alt="image" src="https://github.com/user-attachments/assets/303c6549-19a1-407b-aff8-7595f21b9175" />

Screenshot 1 is setup, the rest of the screenshots shows the following respectively:
- (a) Fan-out of DeviceResource: the SIS already depends on everything the new check needs — BaseObjectResource, PermissionsService, Storage, Condition$And, Condition$Equals, Condition$Permission, Request, Columns$Include. No new class dependency is introduced.
- (b) Fan-in of DeviceResource = 0. No Java class references it. It is reached only at run time, because ApiResourceConfig registers the whole package. This is a reflection/configuration dependency that a static tool cannot see.
- (c) BaseObjectResource has 4 direct subclasses, which fan out to 12 concrete resources. This is the evidence for keeping the change out of the shared base class.
- (d) Fan-in counts: PermissionsService 30, Storage 66, Condition$Equals 42, Condition$Permission 19, ResourceErrorHandler 1. These shared services are reused, not modified, which is why they are "retest only".

#### Tool 2 — Semgrep: finding where device data is written and read

Semgrep is a static analysis tool that searches code by its structure rather than its exact text. You write a search as a small piece of code with placeholders, and Semgrep finds every place in the project that has the same shape. For example, this search finds every call that sets the name of a "Device" object:

(Device $D).setName($X)


$D and $X are placeholders that match anything. Because Semgrep understands Java, it still finds the call when the variable is called "updatedDevice" instead of "device", when the call is split over several lines, or when the object is cast to "Device" first. A plain text search misses all three cases.

pip install semgrep
<img width="1458" height="602" alt="image" src="https://github.com/user-attachments/assets/463cddd1-2abf-4b50-b280-97aaf4060067" />

<img width="1326" height="323" alt="image" src="https://github.com/user-attachments/assets/79c92ad7-735f-4e7f-bd91-70f183a0f1b3" />
<img width="1481" height="240" alt="image" src="https://github.com/user-attachments/assets/2e735720-c8b7-4732-9699-770d7d3f7c70" />
<img width="1462" height="740" alt="image" src="https://github.com/user-attachments/assets/ecb1ddfa-79d1-4417-8d90-e2424245cdb9" />
<img width="1082" height="285" alt="image" src="https://github.com/user-attachments/assets/45a8204f-25b1-4e58-a06e-137e71608abd" />

These screenshots shows the writers of a "Device" row. Only BaseObjectResource.add()/update() and ConnectionManager.addUnknownDevice() write all columns, so only these can set name. Eight other Device writes use Columns.Include(...) for attributes, motion, overspeed, status/lastUpdate or positionId, and never name. Semgrep found two of them by type, even though the variable is not called device: PostProcessHandler:55 (updatedDevice) and DeviceUtil:38 (new Device()). So CommandsManager, MotionEventHandler, OverspeedEventHandler, PostProcessHandler, DeviceUtil and DeviceResource.updateAccumulators() are not impacted and are left out of the CIS.

<img width="1152" height="222" alt="image" src="https://github.com/user-attachments/assets/e074de2b-f1eb-4ad0-8fe3-0d577629dde0" />
This screenshot shows that Device.setName() is called in only one place outside the REST layer: ConnectionManager.addUnknownDevice(), which sets name = uniqueId.

<img width="1038" height="692" alt="image" src="https://github.com/user-attachments/assets/d3641443-8cc1-4a92-a646-96aacb357ba7" />
<img width="637" height="178" alt="image" src="https://github.com/user-attachments/assets/6839a18b-7910-47b9-a8c5-075c35d46112" />
<img width="1043" height="682" alt="image" src="https://github.com/user-attachments/assets/1f12dd6b-daac-4ada-b60d-3a85f3bfbe14" />
<img width="602" height="237" alt="image" src="https://github.com/user-attachments/assets/117a4a94-ae2a-4240-89b3-d3cf33ff9c23" />
<img width="1267" height="50" alt="image" src="https://github.com/user-attachments/assets/00351b9a-a8ac-4e65-978f-22bc08690927" />
<img width="1232" height="70" alt="image" src="https://github.com/user-attachments/assets/1420837a-7018-47af-a848-b3fb249293a4" />

These screenshots shows the readers of the device name: 12 Java classes and 250 notification templates read device.name for display only. Searching for new Condition.Equals("name", $V) returns no results, so no code looks a device up by its name. Nothing relies on names being unique or non-unique

<img width="1466" height="502" alt="image" src="https://github.com/user-attachments/assets/f0915e62-fbf4-4e0a-9437-8372301aed11" />
<img width="1362" height="247" alt="image" src="https://github.com/user-attachments/assets/cf8aba54-f82c-4f09-bab1-8b27cffcc758" />

These screenshots show this schema: inside <createTable tableName="tc_devices">, the only unique="true" constraint is on uniqueid, and the only later index is idx_devices_uniqueid. name has no unique constraint.

<img width="1466" height="473" alt="image" src="https://github.com/user-attachments/assets/57695563-a566-4eeb-9460-4308bed75e89" />
<img width="1480" height="227" alt="image" src="https://github.com/user-attachments/assets/8491b421-dc52-434b-aa93-d7264407d0a9" />

These screenshots shows that MemoryStorage supports only <, <=, >, >= and =, and throws "Unsupported comparison condition" for anything else. This affects how DeviceResource.checkDuplicateName(Device), the proposed new function, may exclude the device's own id.

<img width="1427" height="552" alt="image" src="https://github.com/user-attachments/assets/96e8b6c6-9a8f-4bc6-b2a7-f628392089c2" />

This screenshot shows that ResourceErrorHandler turns any non- WebApplicationException into HTTP 400 with the exception message as the body. Throwing IllegalArgumentException therefore produces the clear error the CR asks for, as BaseObjectResource.java:149 already does for "Maximum group depth exceeded".

### Tool 3 — Version history: `git log` co-change + `git blame`

<img width="1300" height="486" alt="image" src="https://github.com/user-attachments/assets/295f26a6-16a4-41a3-96b5-9274c135d4af" />
<img width="1405" height="512" alt="image" src="https://github.com/user-attachments/assets/56964a41-b487-4e4a-b36e-104196bae0a4" />
<img width="1281" height="622" alt="image" src="https://github.com/user-attachments/assets/774a3c0b-c934-4fca-8eb4-1ff602a67dcc" />
<img width="1282" height="572" alt="image" src="https://github.com/user-attachments/assets/ad8464f0-d727-4c72-8cf1-dc92ebd86eb2" />
<img width="1282" height="587" alt="image" src="https://github.com/user-attachments/assets/befe65fa-6ea2-4bf7-a38f-ebce8f81cbe3" />
<img width="1296" height="557" alt="image" src="https://github.com/user-attachments/assets/32c5cc79-5c57-457b-a6f5-1fe8cde9bd97" />
<img width="1300" height="583" alt="image" src="https://github.com/user-attachments/assets/4539f09d-7ded-4fe9-b0ae-831a9935dc84" />
<img width="1287" height="627" alt="image" src="https://github.com/user-attachments/assets/d5f488d5-730c-4c06-bb5b-c789d10259c8" />
<img width="1287" height="612" alt="image" src="https://github.com/user-attachments/assets/0ef0105b-5472-4ffe-873f-524d325ff57b" />
<img width="1285" height="617" alt="image" src="https://github.com/user-attachments/assets/56b1323a-040b-495e-856b-2bcbec4908c7" />
<img width="1308" height="380" alt="image" src="https://github.com/user-attachments/assets/5301f2ad-51d8-4b7b-99c6-231b419d7c8f" />


The screenshots show the following findings:
- Of the 46 commits touching DeviceResource.java, the files that change most often with it are UserResource (17), BaseObjectResource (13), SimpleObjectResource (12), ExtendedObjectResource (11), ConnectionManager (9), DatabaseStorage (8), PermissionsResource (8) and CacheManager (7). Several co-change partners no longer exist (MainEventHandler, PermissionsManager, DeviceManager, Context). They are legacy refactorings, so they are ignored.
- Closest precedent: commits 989052a1a ("Enforce maximum group hierarchy depth", 2026-09-25) and 8f6f59ac2 ("Prevent group hierarchy cycle") added a validation rule to the same add()/update() flow. 989052a1a changed only one file, and 8f6f59ac2 changed three (BaseObjectResource, AttributeUtil, Storage). git blame lines 84–86 shows the rule was inserted after checkEdit() and before storage.addObject(), which is exactly where the new check must run. This suggests a similar small change footprint for this CR.
