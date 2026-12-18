# Security Policy

## The elephant in the room

Heritrix's user interface and configuration format allow authenticated
users to run arbitrary code, edit local files and so forth. Therefore all
Heritrix operators must necessarily considered fully trusted and the UI
carefully protected as per the [security considerations](https://heritrix.readthedocs.io/en/latest/operating.html#security-considerations)
section of the operating manual. While it would certainly be more secure to have
some level of script sandboxing or alternative user access levels it would
likely require substantial work to implement. So while we'd be interested
in efforts to contribute such improvements these risks are well known and
won't be considered new vulnerabilities.

## Supported Versions

We don't currently backport fixes to older versions of Heritrix.

## Reporting a Vulnerability

Please report vulnerabilities privately using the
[Report a vulnerability](https://github.com/internetarchive/heritrix3/security/advisories/new)
button on the repository's Security tab.

If you consider the vulnerability low risk, you may instead open a GitHub issue
for it.

Vulnerabilities in services on archive.org or Archive-It should be reported to
the [Internet Archive](https://archive.org/about/contact.php).

## Bug Bounty

The Heritrix project is not currently part of a bug bounty program.
