# Security policy

## Reporting a vulnerability

Report it privately: open the repository's **Security** tab and choose **Report a vulnerability**
([direct link](https://github.com/FarukValjevac/SecondBrain/security/advisories/new)). Please do not open a public
issue for it.

Include what you found, the commit you used, and the steps or a small made-up file that triggers it. You will get a
first answer within a week. Once a fix is merged, the advisory is published with credit to you, unless you prefer
otherwise.

## What counts

SecondBrain runs on your computer, listens only on loopback, stores uploaded originals and their text, fetches web
pages you import, and optionally sends passages and questions to Cloudflare Workers AI. Problems in those areas count,
for example:

- an uploaded or imported file that makes it crash, hang, use unbounded memory or disk, or read local files;
- a web page import that reaches a local or private address;
- a request from another website or host name that the application accepts;
- document text that makes the application follow it as instructions or leak other documents;
- a filename, document text, query, answer or credential in logs, metrics, traces or error messages;
- a deleted document that is still searchable or still stored.

SecondBrain has no authentication by design: any program on your own computer can use it. That alone is not a
vulnerability.

## Supported versions

Fixes go into `main`.
