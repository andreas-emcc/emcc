// The release's .bat scripts, double-clicked (external review UX-1 and UX-2, M12; owner AVB): a script started from
// Explorer runs in a window of its own that closes as soon as the script ends, so its last lines (why it did not start,
// or the service's result) could not be read. Wrapped here, the script's body runs as a subroutine and the window then
// waits for a key, but only when Explorer (or "Run as administrator") started it: cmd's command line then names this
// script's folder. From a prompt, PowerShell's ".\start.bat" or a harness's "cmd /c .\start.bat" nothing changes,
// except that PowerShell names the full path too; a key press is then all it costs.

/**
 * `lines`: the script's lines, its "@echo off" and its "rem" header first. Returns the lines with the body as `:main`.
 * `always`: wait after every run (the service scripts, whose result is their last line); otherwise only after a
 * non-zero exit code (start.bat, upgrade.bat: a running server's window stays open anyway).
 */
export function pauseWhenClicked(lines, { always = false } = {}) {
  const first = lines.findIndex((l) => !/^(@echo off|rem( |$))/i.test(l));
  if (first < 0) throw new Error('a script without a body');
  const body = lines.slice(first);
  while (body.length > 0 && body[body.length - 1] === '') body.pop();
  for (const label of [':main', ':clicked']) {
    if (body.some((l) => l.toLowerCase() === label)) throw new Error(`the body has its own ${label}`);
  }
  return [
    ...lines.slice(0, first),
    'setlocal',
    'call :main %*',
    'set "RC=%ERRORLEVEL%"',
    always ? 'call :clicked' : 'if not "%RC%"=="0" call :clicked',
    'exit /b %RC%',
    ':main',
    ...body,
    'exit /b %ERRORLEVEL%',
    // cmd's own command line, without its quotes; Explorer's is: cmd.exe /c ""<folder>\start.bat" ".
    ':clicked',
    'setlocal EnableDelayedExpansion',
    'set "CL=!cmdcmdline:"=!"',
    'set "HERE=%~dp0"',
    'set "REST=!CL!"',
    'for /f "delims=" %%S in ("!HERE!") do set "REST=!CL:%%S=!"',
    'if /i "!REST!"=="!CL!" exit /b 0',
    'echo.',
    'pause',
    'exit /b 0',
    '',
  ];
}

/**
 * The lines that set `name` to the folder in %1, made absolute. A folder given with a backslash at its end, as
 * PowerShell's and cmd's Tab key writes it, keeps it, and then "%NAME%" ends in \", which a program reads as a quote in
 * the path (the owner's upgrade to M12-RC3, 2026-12-26). The dot after it names the same folder and keeps a drive's root.
 */
export function folderArgument(name) {
  return [`set "${name}=%~f1"`, `if "%${name}:~-1%"=="\\" set "${name}=%${name}%."`];
}
