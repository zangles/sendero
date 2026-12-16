# Sendero

A graphical HTTP client inside JetBrains IDEs, in the style of Postman or Bruno: a tree of saved requests on the left, a URL bar with the method, tabs for params, headers and body, and the response below.

> Work in progress. Done so far: YAML storage, the request tree and the request editor. Next: sending requests and showing the response.

## Usage

- **Tree** (*Sendero* tool window, left): folders and requests with their method. Toolbar and right-click menu: New Request, New Folder, Duplicate (Ctrl+D), Rename (Shift+F6), Open as YAML, Delete. A click opens a request; double-click or Enter also moves the focus to it.
- **Request editor**: method and URL bar on top; Params, Headers and Body tabs; the response area below (coming next). The URL bar and the Params table stay in step. Tables add a row as soon as you type in the empty last row; the checkbox disables a row without deleting it.
- Changes are saved to the file automatically. The **Text** tab at the bottom of the editor shows the YAML; edits there are loaded back into the form.

## Request files

Requests live in an `sendero/` folder at the project root, one `*.request.yaml` file per request; subfolders group them. Commit the folder to share it with the team.

```yaml
name: Listar facturas
method: POST
url: '{{baseUrl}}/api/facturas'
params:
  - key: page
    value: 1
  - key: debug
    value: on
    enabled: false
headers:
  - key: Accept
    value: application/json
body:
  type: json            # none | json | xml | text | form-urlencoded
  content: |-
    {
      "estado": "pagada"
    }
```

- `url` has no query string: enabled `params` are appended when the request is sent.
- Every value is read as text (`on`, `007` and `true` stay as written).
- Empty sections are left out; rows with `enabled: false` are kept but not sent.
- The body keeps both `content` (raw types) and `form` (form-urlencoded), so switching the type does not lose what was typed.

## Building

Requires JDK 25 (Gradle can provision it, or point `JAVA_HOME` at the IDE's `jbr` folder).

```bash
./gradlew test buildPlugin -PplatformPath="/path/to/your/IDE"
./gradlew runIde -PplatformPath="/path/to/your/IDE"
```

Without `platformPath` the build downloads PhpStorm `platformVersion` (see `gradle.properties`). The plugin ZIP is written to `build/distributions/`.
