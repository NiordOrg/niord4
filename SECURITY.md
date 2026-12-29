# Security

Niord publishes navigational warnings and notices to mariners, so a flaw in it can matter at
sea. A report of one is welcome.

## Reporting a flaw

Please do not open a public issue or a pull request for a security flaw, and do not describe
it in a discussion.

Use the private form: on this repository's **Security** tab, choose
[**Report a vulnerability**](https://github.com/NiordOrg/niord4/security/advisories/new).
Only the maintainers see what you write there.

A report is easiest to act on when it says:

- what you found, and where: the file, the address or the page;
- how to make it happen, step by step;
- the release or the commit you looked at;
- what you think somebody could do with it.

## What to expect

- We aim to answer within a week that the report is received.
- We tell you what we found, and when a fix is released.
- We name you in the advisory if you want that.
- Please give us reasonable time to release a fix before you publish anything about the flaw.

## Which versions get fixes

The base product is released continuously from `main`. A fix goes into the next release; an
earlier release gets none.

## Running installations

Please do not test against a running Niord installation: no scanning, no attempts to get in,
no load. A local run is made for that: `./start-local.sh` starts the whole product on your own
machine ([README](README.md#try-it)).

A flaw you happen to see in a running installation can be reported with the same form. We pass
it on to those who run it.
