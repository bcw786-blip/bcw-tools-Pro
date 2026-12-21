// The hosted BCW coding tool page (held bundle). Served from
// BCW's own hosting at /dev-tool, never bundled in the app.
// Self-contained: no external libraries, fonts or trackers, so
// it costs almost nothing on free hosting and works in the
// Admin app WebView and any browser. Accessibility first: real
// headings, labels, buttons and lists; a plain textarea editor
// (screen readers handle it fully); status and console lines in
// an aria-live list; every action reachable by swipe/tab.
// Preview and tests run in a sandboxed frame with an opaque
// origin (allow-scripts only, never allow-same-origin): the
// running code cannot read this page, the tool session, BCW
// data or settings. It may use the internet from the
// developer's own device, which is the point of the sandbox.
export const DEVTOOL_PAGE = `<!DOCTYPE html>
<html lang="en">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1">
<title>BCW Coding Tool</title>
<style>
body { font-family: sans-serif; margin: 16px; line-height: 1.5;
  background: #ffffff; color: #111111; }
h1 { font-size: 26px; } h2 { font-size: 21px; margin-top: 28px; }
button, select, input[type=text] { font-size: 18px;
  padding: 12px 16px; margin: 4px 4px 4px 0; }
textarea { width: 100%; box-sizing: border-box; font-size: 17px;
  font-family: monospace; padding: 12px; }
#editor { min-height: 320px; }
label { display: block; font-weight: bold; margin-top: 14px; }
ul { padding-left: 22px; } li { margin: 6px 0; }
#console li { font-family: monospace; word-break: break-word; }
iframe { width: 100%; min-height: 360px; border: 2px solid #444; }
.tagline { text-align: center; color: #333; }
.error { color: #a00000; font-weight: bold; }
@media (prefers-color-scheme: dark) {
  body { background: #0b0e13; color: #f2f5f8; }
  .tagline { color: #c9d4e0; } .error { color: #ff9a9a; }
  iframe { border-color: #c9d4e0; background: #ffffff; }
}
</style>
</head>
<body>
<header>
<h1>BCW Coding Tool</h1>
<p class="tagline">Our thinking, your future</p>
<p id="who">Signing you in from BCW Admin. Please wait.</p>
<p>Your workspace is private to you. No other admin can see
your projects. There is no download or export here: finished
work goes to the Owner with Submit to Owner, and only the Owner
can download a submitted package for checking. Code you run
here runs in a sandbox on this device only. It cannot reach
your BCW account, member data, secrets or settings, and
nothing goes live by itself.</p>
<p id="status" role="status" aria-live="polite"></p>
</header>

<main id="app" hidden>
<section aria-labelledby="projects-h">
<h2 id="projects-h">My projects</h2>
<ul id="projects"></ul>
<label for="new-name">New project name</label>
<input id="new-name" type="text" autocomplete="off">
<label for="new-desc">What will it do (optional)</label>
<input id="new-desc" type="text" autocomplete="off">
<label for="new-template">Start from</label>
<select id="new-template">
<option value="web">Web app: index.html, style.css, app.js</option>
<option value="module">JavaScript feature with a test file</option>
<option value="blank">Blank project with README</option>
</select>
<button id="create-project" type="button">Create project</button>
</section>

<section id="project-box" aria-labelledby="project-h" hidden>
<h2 id="project-h">Project</h2>
<p id="project-info"></p>
<h3>Files</h3>
<ul id="files"></ul>
<label for="new-file">New file path, for example src/app.js</label>
<input id="new-file" type="text" autocomplete="off">
<button id="create-file" type="button">Create file</button>
<button id="rename-file" type="button">Rename open file</button>
<button id="delete-file" type="button">Delete open file</button>
<button id="delete-project" type="button">Delete this project</button>

<h3>Editor</h3>
<p id="editor-info">No file open.</p>
<label for="editor">Code editor</label>
<textarea id="editor" spellcheck="false" autocomplete="off"
 autocapitalize="off" aria-describedby="editor-info"></textarea>
<p id="cursor">Line 1, column 1.</p>
<button id="save" type="button">Save file now</button>
<button id="check" type="button">Check syntax</button>
<button id="run" type="button">Run preview in sandbox</button>
<button id="tests" type="button">Run tests in sandbox</button>
<button id="wrap" type="button">Word wrap on or off</button>
<button id="bigger" type="button">Bigger editor text</button>
<button id="smaller" type="button">Smaller editor text</button>
<label for="find">Find text</label>
<input id="find" type="text" autocomplete="off">
<button id="find-next" type="button">Find next</button>
<label for="replace">Replace with</label>
<input id="replace" type="text" autocomplete="off">
<button id="replace-one" type="button">Replace this one</button>
<button id="replace-all" type="button">Replace all</button>
<label for="goto">Go to line number</label>
<input id="goto" type="text" inputmode="numeric" autocomplete="off">
<button id="goto-btn" type="button">Go to line</button>

<h3>Sandbox preview</h3>
<p>The preview is isolated. Internet calls inside it go from
this device, with no BCW account or data attached.</p>
<iframe id="preview" title="Sandbox preview of your code"
 sandbox="allow-scripts allow-modals"></iframe>

<h3>Console and errors</h3>
<button id="clear-console" type="button">Clear console</button>
<ul id="console" aria-live="polite"></ul>

<h3>Submit to Owner</h3>
<p>Submitting sends a copy of the chosen files to the Owner
for review, with a security scan. Approval only accepts it
for review. It never makes anything live, and you cannot
download the submitted copy back.</p>
<div id="submit-files"></div>
<label for="submit-title">Feature name</label>
<input id="submit-title" type="text" autocomplete="off">
<label for="submit-desc">What does it do</label>
<textarea id="submit-desc" rows="3"></textarea>
<label for="submit-access">Access it needs: permissions,
internet addresses, data. Declare everything honestly.</label>
<textarea id="submit-access" rows="3"></textarea>
<button id="submit" type="button">Submit to Owner for review</button>
</section>

<section aria-labelledby="session-h">
<h2 id="session-h">Session</h2>
<button id="logout" type="button">Close coding tool session</button>
</section>
</main>

<script>
'use strict';
var token = '';
var projectId = '';
var projectName = '';
var openPath = '';
var fileCache = {};
var saveTimer = null;
var dirty = false;
function el(id) { return document.getElementById(id); }
function say(msg, isError) {
  var s = el('status');
  s.textContent = msg;
  s.className = isError ? 'error' : '';
  logLine((isError ? 'Error: ' : '') + msg);
}
function logLine(text) {
  var li = document.createElement('li');
  li.textContent = text;
  el('console').appendChild(li);
}
function api(method, path, body) {
  return fetch(path, {
    method: method,
    headers: { 'content-type': 'application/json',
      'authorization': 'Bearer ' + token },
    body: body === undefined ? undefined : JSON.stringify(body)
  }).then(function (res) {
    return res.json().catch(function () { return {}; })
      .then(function (data) {
        if (!res.ok) {
          var m = (data.error && data.error.message)
            || data.message || ('Request failed: ' + res.status);
          throw new Error(m);
        }
        return data;
      });
  });
}
function fail(e) { say(e.message || String(e), true); }

// ---- sign in with the one-time code from BCW Admin ----
(function signIn() {
  var code = location.hash.replace(/^#/, '');
  history.replaceState(null, '', location.pathname);
  if (!code) {
    el('who').textContent = 'Open the coding tool from BCW '
      + 'Admin, Submit your development, so it can sign you in.';
    return;
  }
  fetch('/api/dev-tool/exchange', {
    method: 'POST',
    headers: { 'content-type': 'application/json' },
    body: JSON.stringify({ code: code })
  }).then(function (res) {
    return res.json().then(function (data) {
      if (!res.ok) throw new Error((data.error
        && data.error.message) || 'Sign-in failed.');
      return data;
    });
  }).then(function (data) {
    token = data.token;
    el('who').textContent = 'Signed in as ' + data.admin.name
      + ' (' + data.admin.role + '). Session ends at '
      + new Date(data.expiresAt).toLocaleTimeString()
      + '. Limits: ' + data.limits.projects + ' projects, '
      + data.limits.filesPerProject + ' files per project, '
      + data.limits.fileKb + ' KB per file, '
      + data.limits.totalMb + ' MB workspace.';
    el('app').hidden = false;
    say(data.note);
    loadProjects();
  }).catch(function (e) {
    el('who').textContent = e.message;
  });
})();

// ---- projects ----
function loadProjects() {
  return api('GET', '/api/dev-tool/projects').then(function (d) {
    var ul = el('projects');
    ul.innerHTML = '';
    if (!d.projects.length) {
      var li = document.createElement('li');
      li.textContent = 'No projects yet. Create your first '
        + 'project below.';
      ul.appendChild(li);
    }
    d.projects.forEach(function (p) {
      var li = document.createElement('li');
      var b = document.createElement('button');
      b.type = 'button';
      b.textContent = 'Open project ' + p.name + ', '
        + p.fileCount + ' files';
      b.addEventListener('click', function () {
        openProject(p.id, p.name);
      });
      li.appendChild(b);
      if (p.description) {
        li.appendChild(document.createTextNode(
          ' ' + p.description));
      }
      ul.appendChild(li);
    });
  }).catch(fail);
}
el('create-project').addEventListener('click', function () {
  api('POST', '/api/dev-tool/projects', {
    name: el('new-name').value,
    description: el('new-desc').value,
    template: el('new-template').value
  }).then(function (d) {
    say(d.message);
    el('new-name').value = '';
    el('new-desc').value = '';
    loadProjects();
    openProject(d.project.id, d.project.name);
  }).catch(fail);
});
function openProject(id, name) {
  projectId = id;
  projectName = name;
  openPath = '';
  fileCache = {};
  el('submit-title').value = name;
  return api('GET', '/api/dev-tool/projects/' + id)
    .then(function (d) {
      el('project-box').hidden = false;
      el('project-h').textContent = 'Project: ' + d.project.name;
      el('project-info').textContent = (d.project.description
        || '') + ' Total ' + d.project.fileCount + ' files, '
        + Math.round(d.project.totalBytes / 1024) + ' KB.';
      var ul = el('files');
      ul.innerHTML = '';
      var box = el('submit-files');
      box.innerHTML = '';
      var head = document.createElement('p');
      head.textContent = 'Files to submit (uncheck any you do '
        + 'not want to send; at most 10 files per submission):';
      box.appendChild(head);
      d.files.forEach(function (f) {
        var li = document.createElement('li');
        var b = document.createElement('button');
        b.type = 'button';
        b.textContent = 'Open file ' + f.path + ', '
          + Math.max(1, Math.round(f.sizeBytes / 1024)) + ' KB';
        b.addEventListener('click', function () {
          openFile(f.path);
        });
        li.appendChild(b);
        ul.appendChild(li);
        var lab = document.createElement('label');
        var cb = document.createElement('input');
        cb.type = 'checkbox';
        cb.checked = true;
        cb.value = f.path;
        cb.className = 'submit-path';
        lab.appendChild(cb);
        lab.appendChild(document.createTextNode(
          ' Submit ' + f.path));
        box.appendChild(lab);
      });
      say('Project ' + d.project.name + ' open. '
        + d.project.fileCount + ' files.');
    }).catch(fail);
}
el('delete-project').addEventListener('click', function () {
  if (!projectId) return;
  if (!confirm('Delete project ' + projectName
      + ' and all its files from your workspace?')) return;
  api('POST', '/api/dev-tool/projects/' + projectId + '/delete',
    {}).then(function (d) {
      say(d.message);
      projectId = '';
      el('project-box').hidden = true;
      loadProjects();
    }).catch(fail);
});

// ---- files and editor ----
function openFile(path) {
  return saveNow(true).then(function () {
    if (fileCache[path] !== undefined) {
      showFile(path, fileCache[path]);
      return null;
    }
    return api('GET', '/api/dev-tool/projects/' + projectId
      + '/file?path=' + encodeURIComponent(path))
      .then(function (d) {
        fileCache[path] = d.content;
        showFile(path, d.content);
      });
  }).catch(fail);
}
function showFile(path, content) {
  openPath = path;
  dirty = false;
  el('editor').value = content;
  el('editor-info').textContent = 'Editing ' + path
    + ' in project ' + projectName
    + '. Changes save by themselves after a short pause.';
  updateCursor();
  say('File ' + path + ' open. ' + content.split('\\n').length
    + ' lines.');
}
function saveNow(quiet) {
  if (!projectId || !openPath || !dirty) return Promise.resolve();
  var path = openPath;
  var content = el('editor').value;
  return api('PUT', '/api/dev-tool/projects/' + projectId
    + '/file', { path: path, content: content })
    .then(function (d) {
      fileCache[path] = content;
      if (path === openPath) dirty = false;
      if (!quiet) say(d.message);
    });
}
el('editor').addEventListener('input', function () {
  dirty = true;
  updateCursor();
  clearTimeout(saveTimer);
  saveTimer = setTimeout(function () {
    saveNow(false).catch(fail);
  }, 2000);
});
el('editor').addEventListener('keydown', function (e) {
  if ((e.ctrlKey || e.metaKey) && e.key.toLowerCase() === 's') {
    e.preventDefault();
    saveNow(false).catch(fail);
  }
  if (e.key === 'Tab') {
    e.preventDefault();
    var t = el('editor');
    var start = t.selectionStart;
    t.setRangeText('  ', start, t.selectionEnd, 'end');
    t.dispatchEvent(new Event('input'));
  }
});
function updateCursor() {
  var t = el('editor');
  var upto = t.value.slice(0, t.selectionStart);
  var line = upto.split('\\n').length;
  var col = upto.length - upto.lastIndexOf('\\n');
  el('cursor').textContent = 'Line ' + line + ', column ' + col
    + (dirty ? '. Unsaved changes.' : '. Saved.');
}
el('editor').addEventListener('keyup', updateCursor);
el('editor').addEventListener('click', updateCursor);
el('save').addEventListener('click', function () {
  dirty = true;
  saveNow(false).catch(fail);
});
el('create-file').addEventListener('click', function () {
  var path = el('new-file').value.trim();
  if (!path) { say('Write the new file path first.', true); return; }
  api('PUT', '/api/dev-tool/projects/' + projectId + '/file',
    { path: path, content: '' }).then(function (d) {
      say(d.message);
      el('new-file').value = '';
      fileCache[path] = '';
      openProject(projectId, projectName).then(function () {
        openFile(path);
      });
    }).catch(fail);
});
el('rename-file').addEventListener('click', function () {
  if (!openPath) { say('Open a file first.', true); return; }
  var to = prompt('New path for ' + openPath, openPath);
  if (!to) return;
  saveNow(true).then(function () {
    return api('POST', '/api/dev-tool/projects/' + projectId
      + '/rename', { from: openPath, to: to });
  }).then(function (d) {
    fileCache[to] = fileCache[openPath];
    delete fileCache[openPath];
    say(d.message);
    openProject(projectId, projectName).then(function () {
      openFile(to);
    });
  }).catch(fail);
});
el('delete-file').addEventListener('click', function () {
  if (!openPath) { say('Open a file first.', true); return; }
  if (!confirm('Delete file ' + openPath + '?')) return;
  api('POST', '/api/dev-tool/projects/' + projectId
    + '/delete-file', { path: openPath }).then(function (d) {
      delete fileCache[openPath];
      openPath = '';
      dirty = false;
      el('editor').value = '';
      say(d.message);
      openProject(projectId, projectName);
    }).catch(fail);
});
el('wrap').addEventListener('click', function () {
  var t = el('editor');
  t.wrap = t.wrap === 'off' ? 'soft' : 'off';
  say('Word wrap ' + (t.wrap === 'off' ? 'off' : 'on') + '.');
});
el('bigger').addEventListener('click', function () {
  var t = el('editor');
  t.style.fontSize = (parseInt(getComputedStyle(t).fontSize, 10)
    + 2) + 'px';
  say('Editor text bigger.');
});
el('smaller').addEventListener('click', function () {
  var t = el('editor');
  t.style.fontSize = Math.max(12,
    parseInt(getComputedStyle(t).fontSize, 10) - 2) + 'px';
  say('Editor text smaller.');
});
el('find-next').addEventListener('click', function () {
  var t = el('editor');
  var q = el('find').value;
  if (!q) { say('Write text to find first.', true); return; }
  var at = t.value.indexOf(q, t.selectionEnd);
  if (at < 0) at = t.value.indexOf(q);
  if (at < 0) { say('Not found: ' + q, true); return; }
  t.focus();
  t.setSelectionRange(at, at + q.length);
  updateCursor();
  say('Found at ' + el('cursor').textContent);
});
el('replace-one').addEventListener('click', function () {
  var t = el('editor');
  var q = el('find').value;
  if (!q || t.value.slice(t.selectionStart, t.selectionEnd)
      !== q) {
    say('Find the text first, then replace it.', true);
    return;
  }
  t.setRangeText(el('replace').value, t.selectionStart,
    t.selectionEnd, 'end');
  t.dispatchEvent(new Event('input'));
  say('Replaced one.');
});
el('replace-all').addEventListener('click', function () {
  var t = el('editor');
  var q = el('find').value;
  if (!q) { say('Write text to find first.', true); return; }
  var parts = t.value.split(q);
  t.value = parts.join(el('replace').value);
  t.dispatchEvent(new Event('input'));
  say('Replaced ' + (parts.length - 1) + ' places.');
});
el('goto-btn').addEventListener('click', function () {
  var n = parseInt(el('goto').value, 10);
  var t = el('editor');
  var lines = t.value.split('\\n');
  if (!n || n < 1 || n > lines.length) {
    say('Line must be between 1 and ' + lines.length + '.', true);
    return;
  }
  var at = lines.slice(0, n - 1).join('\\n').length
    + (n > 1 ? 1 : 0);
  t.focus();
  t.setSelectionRange(at, at);
  updateCursor();
  say('Now at line ' + n + ': ' + lines[n - 1]);
});

// ---- syntax check, sandbox run, tests ----
function checkSyntax(path, content) {
  if (/\\.json$/.test(path)) {
    JSON.parse(content);
    return 'JSON is valid.';
  }
  if (/\\.(js|mjs|cjs)$/.test(path)) {
    new Function(content);
    return 'JavaScript syntax is valid.';
  }
  return 'No syntax checker for this file kind; run the '
    + 'preview to test it.';
}
el('check').addEventListener('click', function () {
  if (!openPath) { say('Open a file first.', true); return; }
  try {
    say(openPath + ': ' + checkSyntax(openPath,
      el('editor').value));
  } catch (e) {
    say('Syntax error in ' + openPath + ': ' + e.message, true);
  }
});
var BRIDGE = '<script>(function(){'
  + 'function send(type,text){parent.postMessage('
  + '{bcwDevConsole:true,type:type,text:String(text)},'*');}'
  + '["log","info","warn","error"].forEach(function(k){'
  + 'var old=console[k];console[k]=function(){'
  + 'send(k,[].slice.call(arguments).map(function(a){'
  + 'try{return typeof a==="object"?JSON.stringify(a):a;}'
  + 'catch(e){return a;}}).join(" "));'
  + 'if(old)old.apply(console,arguments);};});'
  + 'window.addEventListener("error",function(e){'
  + 'send("error",(e.message||"Error")'
  + '+(e.lineno?" at line "+e.lineno:""));});'
  + 'window.addEventListener("unhandledrejection",'
  + 'function(e){send("error","Unhandled promise: "'
  + '+((e.reason&&e.reason.message)||e.reason));});'
  + '})();<' + '/script>';
window.addEventListener('message', function (e) {
  if (e.source !== el('preview').contentWindow) return;
  var d = e.data;
  if (!d || !d.bcwDevConsole) return;
  logLine(d.type + ': ' + d.text);
  if (d.type === 'error') {
    el('status').textContent = 'Sandbox error: ' + d.text;
    el('status').className = 'error';
  }
});
function loadAllFiles() {
  return api('GET', '/api/dev-tool/projects/' + projectId)
    .then(function (d) {
      var jobs = d.files.map(function (f) {
        if (f.path === openPath) {
          fileCache[f.path] = el('editor').value;
          return Promise.resolve();
        }
        if (fileCache[f.path] !== undefined) {
          return Promise.resolve();
        }
        return api('GET', '/api/dev-tool/projects/' + projectId
          + '/file?path=' + encodeURIComponent(f.path))
          .then(function (r) { fileCache[f.path] = r.content; });
      });
      return Promise.all(jobs).then(function () {
        return d.files.map(function (f) { return f.path; });
      });
    });
}
function buildPreview(paths) {
  var htmlPath = paths.indexOf('index.html') >= 0
    ? 'index.html'
    : (/\\.html?$/.test(openPath) ? openPath : '');
  if (htmlPath) {
    var html = fileCache[htmlPath] || '';
    paths.forEach(function (p) {
      var base = p.split('/').pop();
      if (/\\.css$/.test(p)) {
        var link = new RegExp('<link[^>]*href=["\\']'
          + base.replace(/\\./g, '\\\\.') + '["\\'][^>]*>', 'gi');
        html = html.replace(link, '<style>'
          + (fileCache[p] || '') + '<' + '/style>');
      }
      if (/\\.js$/.test(p) && !/\\.test\\.js$/.test(p)) {
        var tag = new RegExp('<script[^>]*src=["\\']'
          + base.replace(/\\./g, '\\\\.') + '["\\'][^>]*>'
          + '<' + '/script>', 'gi');
        html = html.replace(tag, '<script>'
          + (fileCache[p] || '') + '<' + '/script>');
      }
    });
    if (html.indexOf('<head') >= 0) {
      html = html.replace(/<head[^>]*>/i, function (m) {
        return m + BRIDGE;
      });
    } else {
      html = BRIDGE + html;
    }
    return html;
  }
  var js = paths.filter(function (p) {
    return /\\.js$/.test(p) && !/\\.test\\.js$/.test(p);
  }).map(function (p) {
    return '// ' + p + '\\n' + (fileCache[p] || '');
  }).join('\\n');
  if (!js && openPath) js = el('editor').value;
  return '<!DOCTYPE html><html><head><meta charset="utf-8">'
    + BRIDGE + '</head><body><h1>Sandbox run</h1>'
    + '<p>Console output appears in the Console and errors '
    + 'list.</p><script>' + js + '<' + '/script></body></html>';
}
el('run').addEventListener('click', function () {
  saveNow(true).then(loadAllFiles).then(function (paths) {
    el('preview').srcdoc = buildPreview(paths);
    say('Preview running in the sandbox. Console and errors '
      + 'will appear in the list below the preview.');
  }).catch(fail);
});
el('tests').addEventListener('click', function () {
  saveNow(true).then(loadAllFiles).then(function (paths) {
    var tests = paths.filter(function (p) {
      return /\\.test\\.js$/.test(p) || /(^|\\/)test[^/]*\\.js$/
        .test(p);
    });
    if (!tests.length) {
      say('No test file found. Name one like feature.test.js '
        + 'and use test(name, function) with assertEqual.', true);
      return;
    }
    var code = paths.filter(function (p) {
      return /\\.js$/.test(p) && tests.indexOf(p) < 0;
    }).map(function (p) { return fileCache[p] || ''; })
      .join('\\n');
    var harness = 'var __pass=0,__fail=0;'
      + 'function assert(c,m){if(!c)throw new Error(m'
      + '||"assertion failed");}'
      + 'function assertEqual(a,b,m){if(a!==b)throw new Error('
      + '(m||"not equal")+": expected "+JSON.stringify(b)'
      + '+" but got "+JSON.stringify(a));}'
      + 'function test(name,fn){try{var r=fn();'
      + 'if(r&&r.then){r.then(function(){__pass++;'
      + 'console.log("PASS "+name);},function(e){__fail++;'
      + 'console.error("FAIL "+name+": "+e.message);});}'
      + 'else{__pass++;console.log("PASS "+name);}}'
      + 'catch(e){__fail++;console.error("FAIL "+name+": "'
      + '+e.message);}}';
    var testCode = tests.map(function (p) {
      return fileCache[p] || '';
    }).join('\\n');
    el('preview').srcdoc = '<!DOCTYPE html><html><head>'
      + '<meta charset="utf-8">' + BRIDGE + '</head><body>'
      + '<h1>Sandbox tests</h1><script>' + harness + '\\n'
      + code + '\\n' + testCode
      + '\\nsetTimeout(function(){console.log("Tests done: "'
      + '+__pass+" passed, "+__fail+" failed.");},300);'
      + '<' + '/script></body></html>';
    say('Tests running in the sandbox. Results will appear '
      + 'in the Console and errors list.');
  }).catch(fail);
});
el('clear-console').addEventListener('click', function () {
  el('console').innerHTML = '';
  say('Console cleared.');
});

// ---- submit to owner ----
el('submit').addEventListener('click', function () {
  var paths = [];
  var boxes = document.querySelectorAll('.submit-path');
  boxes.forEach(function (b) {
    if (b.checked) paths.push(b.value);
  });
  if (!paths.length) {
    say('Choose at least one file to submit.', true);
    return;
  }
  if (paths.length > 10) {
    say('At most 10 files per submission. Uncheck '
      + (paths.length - 10) + ' file(s).', true);
    return;
  }
  if (!confirm('Submit ' + paths.length
      + ' file(s) to the Owner for review? Approval only '
      + 'accepts it for review; nothing goes live.')) return;
  saveNow(true).then(function () {
    return api('POST', '/api/dev-tool/projects/' + projectId
      + '/submit', {
        title: el('submit-title').value,
        description: el('submit-desc').value,
        requestedAccess: el('submit-access').value,
        paths: paths
      });
  }).then(function (d) {
    say(d.message);
  }).catch(fail);
});
el('logout').addEventListener('click', function () {
  api('POST', '/api/dev-tool/logout', {}).then(function (d) {
    token = '';
    el('app').hidden = true;
    el('who').textContent = d.message;
    say(d.message);
  }).catch(fail);
});
</script>
</body>
</html>
`;
