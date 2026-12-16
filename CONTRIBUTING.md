# Contributing to Heritrix

## I have a question (or an answer)

Check if your question has already been answered in [discussions](https://github.com/internetarchive/heritrix3/discussions) and if not [start a new Q&A discussion](https://github.com/internetarchive/heritrix3/discussions/new?category=q-a).

Answering questions from other users is both helpful to the community and also a good way to improve your understanding of Heritrix. To receive notifications of new discussions click the **Watch** button and then **Custom** and select **Discussions** and **Issues**.

## I found a bug or have a feature request

If it's a security bug, please use the [Report a vulnerability](https://github.com/internetarchive/heritrix3/security) button.

Otherwise, check for an [existing issue](https://github.com/internetarchive/heritrix3/issues), if there is one:

* Add a :+1: reaction to show your interest
* Add a comment if you have additional information or suggestions
* Subscribe to the issue to get follow-up notifications

If there's no existing issue, file a new one.

**For bugs:** make sure to include your Heritrix version and instructions for how to reproduce the problem plus any relevant non-default configuration.

**For feature requests:** make sure to explain your use case and why you want it.

## I want to make a change

You can submit a [pull request on GitHub](https://github.com/internetarchive/heritrix3/pulls) against the `master` branch. For small changes, opening a pull request directly is acceptable, but to get earlier feedback for larger changes or discuss approaches please file an [issue first](https://github.com/internetarchive/heritrix3/issues).

If you'd like to work on an issue someone else opened, first comment on it to explain how you plan to implement it. This gives maintainers a chance to give feedback and avoids several people duplicating effort.

Before submitting please self-review your pull request. Avoid unnecessary changes such as code reformatting or touching unrelated parts of the codebase. When making a large set of changes please break them up into a set of commits so that they can be more easily reviewed.

If you're using AI assistance please manually review and tidy up your changes. You're responsible for every change you submit and should understand it well enough to be able to explain it.

A maintainer will review your pull request and may give feedback, ask for changes or merge it as is. Pull requests that don't fit with the direction of the project or are superseded by other changes may be closed. Sometimes a maintainer may implement the change themselves instead.

Heritrix is maintained by a small group, so reviews may take some time. If a pull request hasn't had a response after a couple of weeks, feel free to ask for an update.

## Development

### Building and running tests

Heritrix requires Java 17 or later and is built with [Maven](https://maven.apache.org/). To build it and run all the tests:

```bash
mvn package
```

The distribution is written to `dist/target/heritrix-<version>-dist.tar.gz`. To try your build, extract it and run `bin/heritrix -a admin:admin`, then open https://localhost:8443/ in your browser.

While developing it's quicker to run Heritrix from your IDE. Open the project as a Maven project and create a run configuration for `org.archive.crawler.Heritrix` with the program arguments `-a admin:password` and the repository root as the working directory. To use beans from `contrib/`, run it with the `contrib` module's classpath.

To run the tests use:

```bash
mvn test
```

Some slow tests are skipped by default. The browser tests run with `-DrunBrowserTests=true` and need a locally installed browser. Other slow tests run with `-DrunSlowTests=true`. You only need to run these if your change affects that area.

### Building the documentation

The documentation in `docs/` is built with [Sphinx](https://www.sphinx-doc.org/) and hosted on [ReadTheDocs](https://heritrix.readthedocs.io/).  The bean reference is generated from the compiled code, so build the project with Maven first. Then install Sphinx in a virtual environment and build the HTML into `docs/_build/html`:

```bash
python3 -m venv .venv
.venv/bin/pip install -r docs/requirements.txt
PATH=$PWD/.venv/bin:$PATH make -C docs html
```

## License

Heritrix is licensed under the [Apache License, Version 2.0](LICENSE). By submitting a pull request you agree that your contribution is licensed under the same terms.
