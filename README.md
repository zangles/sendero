# Sendero

<img src="art/iconmaterial.png" alt="Sendero icon" width="128">

A graphical HTTP client inside JetBrains IDEs, in the style of Postman or Bruno: a tree of saved requests on the left, a URL bar with the method, tabs for params, headers and body, and the response below.

Features:

- Saved requests in a tree, one YAML file each, in a folder of their own shared by all your projects.
- Environments and `{{variables}}`, with completion; secrets in the IDE's password store; variables from a `.env` file.
- Bearer and Basic auth, header suggestions, docs per request, timeouts and cookies.
- JSON, XML, text, form, multipart (with files) and file bodies.
- Import from curl, Bruno, Postman and `.http` files; copy as curl.
- History of sent requests, with their responses.

## Usage

- **Tree** (*Sendero* tool window, left): folders and requests with their method. Toolbar and right-click menu: New Request, New Folder, New Collection, Duplicate (Ctrl+D), Rename (Shift+F6), Open as YAML, Delete. New Collection always creates a top-level folder, with its own environments and cookies; New Folder creates a subfolder of the selected folder (a top-level one when nothing is selected). With nothing selected, New Request uses the current project's collection. A click opens a request; double-click or Enter also moves the focus to it.
- **Request editor**: method and URL bar on top; Params, Auth, Headers, Body, Docs and Settings tabs; the response below. **Send** (or Ctrl+Enter) saves and sends the request; while it runs the button cancels it. The response shows the status, time and size, the body (JSON is indented, with highlighting and folding) and the headers. The URL bar and the Params table stay in step. Tables add a row as soon as you type in the empty last row; the checkbox disables a row without deleting it.
- Changes are saved to the file automatically. The **Text** tab at the bottom of the editor shows the YAML; edits there are loaded back into the form.

## Request files

Requests live outside your projects, in one folder shared by all of them: `~/.sendero` by default (change it in *Settings → Tools → Sendero*, for example to a synced folder or a git repository of its own). One `*.request.yaml` file per request; subfolders group them. Each top-level folder is a collection, with its own environments and cookies. A new request goes to a collection named after the current project, created on first use; the tree shows it in bold, and the collections of every other project are one click away.

```yaml
name: List invoices
method: POST
url: '{{baseUrl}}/api/invoices'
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
  type: json            # none | json | xml | text | form-urlencoded | multipart | file
  content: |-
    {
      "status": "paid"
    }
```

- `url` has no query string: enabled `params` are appended when the request is sent.
- Every value is read as text (`on`, `007` and `true` stay as written).
- Empty sections are left out; rows with `enabled: false` are kept but not sent.
- The body keeps `content` (raw types), `form` (form-urlencoded), `multipart` and `file`, so switching the type does not lose what was typed.

## Sending

- A URL without scheme gets `http://`. Enabled params are appended and percent-encoded; `%XX` already typed is kept.
- `Accept: */*` and `User-Agent: Sendero` are added unless you set them; `Content-Type` follows the body type unless you set it.
- HTTPS uses the IDE's certificates (the operating system's plus the ones accepted in the IDE), so local sites such as Laravel Herd's `https://*.test` work.
- Redirects are followed. Undefined `{{variables}}` are reported instead of being sent literally.

## Environments

- Each collection (top-level folder) can have environments (`local`, `prod`…), each with its variables. Requests inside the folder, subfolders included, use them as `{{name}}` in the URL, params, headers and body. Values may use other variables.
- Choose the active environment in the combo next to the URL; edit them with *Manage Environments…*, the last option of that combo, or *Environments…* in the tree's right-click menu. The choice is remembered per folder in the IDE settings, so switching does not change any file.
- They are stored as plain text in `environments.yaml` inside the folder. Keep that in mind if the collection is a git repository.
- Built-in dynamic variables: `{{$uuid}}`, `{{$timestamp}}`, `{{$isoTimestamp}}`, `{{$randomInt}}`.

## Header suggestions

Typing in the Key column of Headers offers common header names; the Value column offers common values for some headers (`Content-Type`, `Accept`, `Authorization`, `X-Requested-With`…). ↑/↓ to move, Enter or Tab to take one, Esc to close.

## Auth

The Auth tab sends an `Authorization` header: *Bearer Token* (`Bearer <token>`) or *Basic Auth* (username and password, base64-encoded). Variables work in these fields, so the token can come from the active environment (`{{token}}`). If Headers also has an `Authorization` row, that row is sent and the response shows a warning. Like environment values, the token and password are saved as plain text in the request file.

## Import from curl

- *Import > cURL…* in the tree (toolbar or right-click) asks for a curl command and shows what will be imported as you type. If the clipboard holds one, it is already pasted. The new request goes to the selected folder, or to the project's folder.
- Pasting a curl command into the URL bar of a request replaces that request (keeping its name), as in Postman.
- Both forms that browsers copy work: *Copy as cURL (bash)* and *Copy as cURL (cmd)*.
- Method, URL and query, headers, body (`-d`, `--data-raw`, `--data-urlencode`, `--json`), `-u` and `Authorization: Bearer/Basic` (to the Auth tab), `-A`, `-e`, `-b` and `-G` are imported. Browser headers such as `sec-fetch-*` come unchecked. `-F` / `--form-string` (multipart, files included), `--data-binary @file` and `-T` (file bodies) are imported too. What cannot be imported (`-d @file`, unknown options) is listed.

## Import from Bruno or Postman

*Import > Bruno, Postman or .http Collection…* in the tree. Choose:

- **Bruno:** the collection folder, in either format: the YAML one (`opencollection.yml`) or the classic `.bru` one (`bruno.json`).
- **Postman:** the collection's JSON export (*Export > Collection v2.1*), plus, optionally, environment exports, selected together.

A preview shows what will be created and what cannot be imported before anything is written. The collection becomes a Sendero collection (a top-level folder) named after it, with its folders, requests and environments. Folder and collection headers are copied into each request, and their auth into the requests that inherit it, since Sendero has no folder settings. Path params (`:id`) are replaced by their value. Postman collection variables become an environment, or fill the variables the imported environments lack.

Importing again into an existing folder is safe: requests that already exist are kept as they are, and existing environments only get the variables they lack.

Not imported (and listed): scripts, tests and assertions; GraphQL bodies; auth types other than Bearer, Basic and API key; non-HTTP requests. Bruno secret variables have no value in its files, so they come empty.

## Copy as curl

The copy button next to the environment combo, or *Copy as cURL* in the tree's right-click menu, puts the request on the clipboard as a bash curl command (it also works in Git Bash, WSL and macOS). It is what Sendero sends: variables resolved with the active environment, the URL encoded, the Auth tab as `Authorization` or `-u`, and the body's default `Content-Type`. Sendero's default `Accept` and `User-Agent` are left out, since curl sends its own. Undefined variables are reported instead of being copied.

## History

The lower part of the Sendero tool window, *History*, lists every sent request, newest first (drag the divider to resize it): time, method, name, status, time taken and environment. Filter it by name, URL, status or environment. Double-click (or Enter) shows the response as it came and the request as it was saved; *Open Request* goes to it in the tree. The request is kept with its `{{variables}}`, so environment values such as tokens are not copied into the history; the final URL is kept resolved.

It is stored in the IDE's system folder, outside the collection, so it never ends up in a shared folder or a git repository. *Settings > Tools > Sendero > History size* sets how many entries are kept (200 by default, 0 turns it off). Bodies over 2 MB are kept cut.

## Variable completion

Typing `{{` in the URL, a param or header, the Auth fields or the body offers the folder's variables, with the active environment's value next to each, and the dynamic ones. ↑/↓ to move, Enter or Tab to insert, Esc to close. Variables the request uses that the active environment does not define are listed under the URL bar, before sending.

## Finding requests and moving them

- The field above the tree filters it by name, method or URL; folders that hold matches stay.
- Drag a request or folder onto a folder to move it there, onto a request to move it next to it, or onto empty space to move it to the top level. A name already taken in the target is refused, not overwritten.

## Response

- The search button (or Ctrl+F in the body) opens the find bar on the body; the save button writes the body, as received, to a file.
- The response goes on the right of the request in wide editors and below it in narrow ones. *Settings > Tools > Sendero > Response position* fixes it below or on the right instead.

## Docs

The *Docs* tab keeps notes about the request in Markdown (saved in its YAML as `docs:`): *Edit* to write them, *Preview* to read them rendered. Imports from Bruno and Postman bring their docs and descriptions along, and comments above a request in a `.http` file become its docs.

## Timeout and cookies

- *Settings > Tools > Sendero > Default timeout* says how long to wait for a response (60 seconds by default, 0 for no limit). A request can set its own in its *Settings* tab; `--max-time` in an imported or copied curl maps to it.
- Cookies the servers set are sent back on the next requests of the same collection, redirects included, as a browser does: log in once and the session follows. They are kept on this machine, in the IDE's system folder, never in the requests folder. See or delete them with *Cookies…* in the tree's context menu, or *Manage Cookies…* in a request's *Settings* tab.

## Import .http files

*Import > Bruno, Postman or .http Collection…* also takes `.http` / `.rest` files (JetBrains HTTP Client and VS Code REST Client) or a folder with them: requests separated by `###`, names from `###` or `# @name`, comments as docs, `# @timeout`, `{{variables}}`. Environments come from `http-client.env.json` next to the files (`$shared` included); `http-client.private.env.json` only gives the variable names, its values are secrets and are not copied. `@name = value` file variables fill the gaps. Multipart bodies (with `< ./file` parts) and bodies read from a file (`< ./file`) are imported, with paths made absolute. Response handler scripts are left out, with a note.

## Secrets

Tick *Secret* next to a variable in *Manage Environments…* and its value leaves `environments.yaml`: the file keeps only `secret: true`, and the value goes to the IDE's password store (on Windows the Credential Manager; elsewhere the keychain or KeePass, as set in *Settings > Appearance & Behavior > System Settings > Passwords*). The collection can then be shared or kept in git without tokens in it; each person sets the secret values once on their machine.

- Secret values show as `••••••••` in the dialog and as *secret* in the `{{` completion, never in clear.
- A secret without a value on this machine is listed under the URL bar and is not sent empty.
- Secrets imported from Bruno and Postman come marked as secret; the values in `http-client.private.env.json` go straight to the password store.
- The history keeps `{{name}}` instead of secret values that end up in the URL.
- *Copy as curl* does put the real values in the command: it is meant to be run.

## Variables from a .env file

Many projects (Laravel among them) already keep their URLs and keys in a `.env` file. In *Manage Environments…*, pick that file in *Variables from file* and its keys are available as `{{env.NAME}}` in that environment: `{{env.APP_URL}}/api/invoices`. Each environment has its own file, so `Local` can use `.env` and `Testing` can use `.env.testing`.

- The file is read live: change it and the next request uses the new values. Nothing is copied into the collection.
- The `env.` prefix keeps these apart from the environment's own variables, so names never clash. Own variables can build on them: `baseUrl = {{env.APP_URL}}/api`. Names starting with `env.` are reserved.
- `{{process.env.NAME}}` works too, so Bruno collections that read Bruno's `.env` work once that file is linked.
- The path is kept in the IDE settings on this machine, never in `environments.yaml`: each person links their own file.
- Values are treated as sensitive: the `{{` completion shows *from .env*, not the value, and the history keeps `{{env.NAME}}` for the values the request uses and for keys that look like credentials (`*_KEY`, `*_SECRET`, `*_TOKEN`, `*_PASSWORD`…).
- Under the URL bar Sendero says why an `{{env.…}}` is missing: no file linked, file not found, or key not in the file.
- Format as Laravel reads it: `KEY=value`, `export`, `#` comments, single quotes (literal), double quotes (escapes, several lines) and `${OTHER}` references.

## Files in the body

Two body types send files:

- **multipart** (`multipart/form-data`, as an HTML form with uploads): a table of fields; tick *File* on a row and its value is a file, picked with the chooser (the button in the cell, or *Add Files…* in the table's toolbar, which adds `file`, or `files[]` for several). Text and file fields can be mixed; each file goes with its name and Content-Type.
- **file**: one file sent as it is (an image, a PDF, a ZIP…), with its Content-Type unless the request sets one. Under the path, Sendero shows its name, size and type.

Paths:

- A file picked inside the collection folder is saved relative to the request (`files/invoice.pdf`), so the collection can be moved or kept in git with its files. A file outside is saved with its absolute path.
- `~/` is the home folder, and paths may use variables: `{{env.STORAGE_PATH}}/test.pdf`.
- A missing file is marked in red in the table and stops the send with a message, instead of sending an empty part.
- Files are streamed, not loaded in memory, so large uploads work.
- *Copy as curl* writes them as `-F 'field=@"/path"'` and `--data-binary '@/path'`, with absolute paths.

```yaml
body:
  type: multipart
  multipart:
    - key: description
      value: March invoice
    - key: attachment
      value: files/invoice.pdf
      type: file
```

## Building

Requires JDK 25 (Gradle can provision it, or point `JAVA_HOME` at the IDE's `jbr` folder).

```bash
./gradlew test buildPlugin -PplatformPath="/path/to/your/IDE"
./gradlew runIde -PplatformPath="/path/to/your/IDE"
```

Without `platformPath` the build downloads PhpStorm `platformVersion` (see `gradle.properties`). The plugin ZIP is written to `build/distributions/`.
