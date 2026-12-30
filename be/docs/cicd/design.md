# How the base product is built, versioned and released

**Status:** in use. Agreed 2026-07-07 as part of one design for the product, the countries and their
deployment. Since 2026-12-16 this file holds the base product's part only: the repositories, the versions, the
artifacts, the bump and the base product's CI. The section numbers are unchanged, since the code and the
plans under `docs/` cite them; a section that moved says so.
**Scope:** from a merge in this repository to a published version and the pull request that offers it to a
country. How Denmark and Greenland are deployed (staging, production, the cluster) is in the deployment documents of the Danish and Greenland deployments (a private repository; [`README.md`](README.md), *Ownership*).

---

## 1. Goals and principles

The problem being solved: today a fix in the generic backend requires a chain of manual steps — release the Java library, bump the version downstream, rebuild the country application, release it, deploy it. The same chain exists for the frontend. With two countries this multiplies.

The design rests on five principles:

1. **Every merge is a release candidate.** No human "release" ceremony exists in the internal flow. Every merge to `main` in the generic repo publishes real, versioned, fully-tested artifacts.
2. **One propagation mechanism per leg.** *(Rewritten 2026-11-03; until then "one propagation mechanism everywhere": Renovate moving Maven jars, language packs, image tags and chart versions through the whole system.)* The countries' leg is the Niord base bump app's pull request, opened or moved by the base product's publish run minutes after each release, never merged by the app, with the pinned language packs moved in the same pull request (§4). How a deployment takes a country's new image is that deployment's own matter.
3. *(Git is the deployment interface: moved to the deployment documents, 2026-12-16.)*
4. *(An environment is a directory: moved to the deployment documents, 2026-12-16.)*
5. **A version that exists passed everything.** Artifacts are published only after the full test suite (including integration tests) is green, so downstream automation never has to wonder whether a version is safe.

---

## 2. Repositories

| Repo | Visibility | Contents | Publishes |
|---|---|---|---|
| `niord` — `NiordOrg/niord4` at the move, public (decided 2026-11-17; `NiordOrg/niord` until then, 2026-10-06, §11), the earlier private repository until then | public (OSS) | `be/` Maven modules — the `niord-base` library and the generic English deployable `niord-app` — + `fe/` Angular 22 workspace with both applications, country-unaware | jars and the frontend source zip (Maven), Helm charts (OCI) — one shared version per merge |
| `niord-dk` — `SIFA-DK/niord-dk` | public¹ | `be/` + `fe/` — DK's frontend built from the source zip with the country kit | container images `niord-app-dk` (the deployable: backend + its build of the administration app) and, for the public site, `niord-dk-info` |
| `niord-gl` — `SIFA-DK/niord-gl` | public¹ | `be/` + `fe/` — GL's frontend built from the source zip with the country kit | container images `niord-app-gl` and `niord-gl-info` |

¹ Niord is an open source product used by several countries; `niord-dk` and `niord-gl` are SIFA's two installations of it, built on the published product the way any adopter's are. They are separate repositories for that reason alone (corrected 2026-10-06; until then this note said "political reasons"): the one repository exists because the Spring port and the frontend rewrite were easier in one tree, and it is private as a workshop, not as a policy. Making SIFA's installations public ("people can see how it is run") is intended and **pending a security audit** of their content — see §11. They always track the same generic version (enforced by automation, §4).

All three code repos were one repository, this one, until the split: the backends left on 2026-10-06 (step B) and the frontends in the country split's P5 and P6 (2026-10-22/23); §2.1 is the mapping as it was applied.

### 2.1 From the monorepo to the target repos

What in the monorepo went where. The country layers existed as directories, so DK and GL split at the same time — the original plan's "GL as Phase 5, a copy of the DK shape" is superseded.

| In the monorepo until the split | Target repo | Note |
|---|---|---|
| `be/niord/` — `org.niord.base:niord-base` (core, web, model, shared IT harness) | `niord` `be/` | the published jar every country pins |
| `be/niord-app/` — `org.niord.app:niord-app`, the generic English deployable | `niord` `be/` | **decided 2026-09-22:** `niord` publishes it as a generic image, `niord/niord-app-be:4.0.<run>` (renamed 2026-10-03 to `niord/niord-app-en`, see `docs/image-split-plan.md` step 2) in Harbor (`publish.yml`), for demo and ephemeral environments and outside adopters; no jar in GitHub Packages |
| `be/pom.xml` — reactor parent `org.niord:niord-parent`, version `${revision}` (default `4.0.0-SNAPSHOT`, flatten-maven-plugin for the installed poms) — *done 2026-09-22* | `niord` `be/` | **decided 2026-10-06 (reversing "instead of inheriting the parent"):** a country pom names `org.niord:niord-parent:4.0.<run>` as its parent (empty `relativePath`, resolved from GitHub Packages) and `niord-base` at `${project.parent.version}`, so one literal moves per bump. Only that resolves the dependency set `niord-base` was tested with — the Jackson overrides, the retained library versions, the repositories (`docs/image-split-plan.md` §7.2.2); the `<modules>` list of a parent read from a repository is ignored. `maven.deploy.skip` stays on the deployables. `github.repository` in the parent is `NiordOrg/niord` since 2026-10-06 and does not change at the move |
| `be/niord-dk/` — `org.niord.dk:niord-dk` | `niord-dk` `be/` | moved 2026-10-06 (step B) |
| `be/niord-gl/` — `org.niord.gl:niord-gl` (was under the DK group id until 2026-09-22) | `niord-gl` `be/` | moved 2026-10-06 (step B) |
| `fe/`, the base product (country-unaware since the country split's P7) | `niord` `fe/` | published as the source zip `niord-fe-src`; `fe/` is one Angular workspace with two applications, the administration app (`fe/ui-apps/admin/`) and the public site (`fe/ui-apps/info/`), and the shared `fe/styles/`, `fe/shared-map/` and `fe/shared-html/` |
| *History:* DK's frontend — its folders under both applications' `country-specific/`, its build configurations in `fe/angular.json`, `fe/styles/tokens.dk.css` and the public site's DK asset overlay | **`niord-dk` `fe/`**: moved in the country split's P5 (2026-10-22, [`docs/fe-country-split-plan.md`](../../../docs/fe-country-split-plan.md)) and deleted from the base product's repository in its P7 (2026-10-06 had settled `niord` `fe/` in Phase 1 and the country's in Phase 8) | `niord-dk` builds its frontend from the source zip `niord-fe-src` with the country kit. The administration app's bundles reached the country images through GitHub Packages beside `niord-base` — **built 2026-10-06:** `org.niord.web:niord-web-admin:4.0.<run>`, a pom and a zip per deployable under its classifier, each with `index.html` at the archive root, the classifier `en` only since P7 and `en`/`dk`/`gl` in versions before it; a country pipeline unpacked its bundle at the base version it pinned (`maven-dependency-plugin`) and handed the directory to `publish-images.sh` as `WEB_DIR`, until it built its own bundle from the source zip. The `tag` job's prune to the newest 20 versions, for the organisation's 500 MB of private Packages, went with the change of registry (§5); `retract-version.yml` removes one version by hand |
| *History:* GL's frontend — the same set for GL, with `fe/styles/tokens.gl.css`, the administration app's GL asset overlay and the public site's | **`niord-gl` `fe/`**: moved in the country split's P6 (2026-10-23) and deleted from the base product's repository in its P7 | the same |
| `fe/ui-apps/info/Dockerfile`, its allow-list `Dockerfile.dockerignore` and `nginx/` — the public site's container, packaging a built `dist`, one image per country (`niord-<cc>-info`), built, tested and pushed by each country's image pipeline from its own build (`npm run image:info`, the country kit's `templates/image.yml`) | `niord` keeps them, and they travel in the source zip; the base product's repository packages the base build by hand only (`npm run image:info -- --tag niord-info`) and publishes no image of the public site. The base chart's `info` component runs a country's image under its app image's tag (since 4.0.151; [`docs/public-site-deploy-plan.md`](../../../docs/public-site-deploy-plan.md)) | the public site's images are the one frontend image that exists; the FE image story (§11) is about the administration app |
| `be/niord/scripts/regen-test-seed-postgres.sh` — the IT fixture (`niord-base-data.sql`, in the test-jar) | `niord` | since C4b (`docs/code-data-config-plan.md` §7.4) it builds the fixture from `be/niord/bootstrap/` and `be/niord/sample/`: the suite's own `NiordTestApplication` applies the base product's archive through the bootstrap runner, `load-sample.sh` loads the sample after it, and no deployable is involved (until 2026-10-06 the script booted the DK deployable on its base-data archive). `be/niord/seed/` (the demo archive and its `niord.json`) was deleted in C4b. The sample holds areas, charts, categories, domains, series, publications, sources, mailing-list *definitions* and messages written for it, with `example.org` addresses only |
| `be/k8s/helm/niord/` — one chart, six components behind enable flags (the sixth, `info`, the public site, off by default), Harbor-ready images, no subcharts, versioned with the release | `niord` (chart source, published as OCI) | one chart rendered as app-only and infra-only releases, not separate app and infra charts (decided 2026-09-22); the remaining seams from the deploy repo's open issue 1 land in Phase 3 |
| `be/k8s/docker/Dockerfile`, `scripts/split-jar.sh`, `scripts/publish-images.sh`, `scripts/build-image.sh` — parameterised on the module (`--module niord-gl`), *done 2026-09-22*; the third-party jars in a reproducible layer of their own, *done 2026-10* (`docs/image-split-plan.md`) | `niord` keeps them (they build any deployable). A country pipeline **calls** `split-jar.sh` and `publish-images.sh` of the base version it pins and does not copy them: the dependency layer's bytes come from the tree the script makes and the Dockerfile's `COPY`, so a drifted copy stores a 158 MB layer of its own with no failing step. **Since 2026-10-06 the four files travel as the package `org.niord:niord-image-tools:4.0.<run>` (zip) in `NiordOrg/niord`'s registry**, published by the build job beside `niord-base`; the country pipeline unpacks it, as it unpacks its bundle. Since the code/data/config plan's C5b the zip also carries the backend override check (`scripts/check-overrides.sh` with `scripts/CheckOverrides.java`), which a country pipeline runs over its jar after its package step ([`country-api.md`](../country-api.md), Overrides). (Until then the plan was a checkout of `be/k8s` at the tag — which a country repository cannot make while the product repository is private without a credential of it.) `build-image.sh` is the monorepo's local build and gets a country variant then. | the same jars need the same dependency management: only a country pom that inherits `niord-parent` at the pinned base version resolves `niord-base`'s dependency set (image plan §7.2) |
| `be/k8s/README.md`, `be/k8s/scripts/secom-*`, `secom-test-client/` | `niord` (operational reference; the deploy repo vendors a snapshot under `reference/`) | |
| `.github/workflows/be-ci.yml`, `fe-ci.yml`, `info-ci.yml`, `publish.yml`, `retract-version.yml` | `niord` (the publish leg of §5 is `publish.yml`); the country repos get the country pipeline | `info-ci.yml` is the public site's CI, beside `fe-ci.yml` for the administration app |
| `be/docker-compose.yml`, `start-local*.sh`, `be/dev`, `be/test-it` | `niord`; the country repos need the cross-repo variant of the local loop (§3) | |
| `be/docs/cicd/` | `niord` keeps the base product's release; the deployment documents moved to the deployment repository on 2026-12-16 | |

**Rules that make public country repos safe (public code, private environment):**

- Country repos contain code and *sample* config only — zero real hostnames, IPs, credentials, or environment values.
- Everything environment-specific lives in a country's private deployment repository: values, domains, sizing, secret material (sealed).
- GitHub secret scanning + push protection enabled on all public repos; CI logs are treated as public output.
- Known and accepted: a security fix is publicly visible on merge, before prod runs it. This is already true of the generic OSS repo today; fast staging→prod promotion keeps the window small.

**`niord-info`** is no longer a repository of its own: it is the public site in `fe/ui-apps/info/` (since 2026-09-22); its country parts are the country repositories' since the country split's P5 and P6, like the administration app's (the rows above), and its two upstream repositories are archived at its cut-over. **`niord-proxy`** continues as-is (a generic repo); if its country-specific parts are pure config, it needs no country code at all — a generic image + per-country values in the deployment. If code, it becomes a directory in `niord-dk`/`niord-gl` — never a new repo.

---

## 3. Versioning and artifacts

**Scheme:** `4.0.<ci-run-number>` — monotonic, sortable, bot-friendly, traceable (every publish tags the commit `v4.0.<run>`). In this repository the run number plus 181, so its run 1 is 4.0.182, after 4.0.181, the last version the earlier private repository published (decided 2026-11-17; implementation plan, step D).

**Mechanics in `niord`:** Maven CI-friendly versioning — root pom declares `<version>${revision}</version>` with default `<revision>4.0.0-SNAPSHOT</revision>`, so local development is unchanged; CI publishes with `-Drevision=4.0.<run>`. In place since 2026-09-22 (`be/pom.xml`, with flatten-maven-plugin `resolveCiFriendliesOnly` so installed poms carry the literal version; `run.sh`/`start-local.sh` read the default through `NIORD_VERSION`). The frontend source zip (`niord-fe-src`) and the Helm chart are stamped with the same version in the same pipeline run, so **one version number identifies a compatible BE + FE + chart set**. The chart's appVersion is that same number and is the generic image's default tag. **Since the repository split (2026-10-06) a deployment names two versions:** the chart version, which is the product's base version, and the country's image, which the country repository built on that base and tagged `<base>.<run>` (e.g. `4.0.59.1`). The two must agree on the base version. A BE-only change still bumps the shared version (country FE images rebuild harmlessly); this lockstep is deliberate — it makes FE/BE skew structurally impossible.

**Where artifacts go:**

| Artifact | Registry | Consumers |
|---|---|---|
| jars, the administration app's bundle (`niord-web-admin`, zip, classifier `en`; 2026-10-06; versions before the country split's P7 also carry `dk` and `gl`), the image tools (`niord-image-tools`, zip; 2026-10-06), the local-run files `org.niord:niord-local-run` (zip, every publish from P8a, NG-9: the launcher library, `bootstrap.sh`, `load-sample.sh` with the sample, the compose file and the local realm, built by `be/scripts/local-run-zip.sh`; a country's local run fetches it; never an image input; versions before the kit move's KM-3 also carry `country-api.md`), the base product's frontend source zip `org.niord.web:niord-fe-src` (zip, every publish from P4; country set-ups fetch it by `dependency:copy`, [`docs/fe-country-split-plan.md`](../../../docs/fe-country-split-plan.md) §3.1–§3.2), the country kit `org.niord:niord-country-kit` (zip, every publish from the kit move's KM-3: the kit's set-up, guides, templates, data files and example country as `country-kit/kit-include.json` selects them, the backend contract `docs/country-api.md` copied from `be/docs/country-api.md`, its one published home, and the marker `kit.json`; built and checked by `country-kit/source-zip.mjs --package kit`, with its include list, the import-closure check and the country-word guard; attached to the release with its own sha256 line) | GitHub Packages | country repo CI. **Published to the registry of `NiordOrg/niord` since 2026-10-06, not to this repository's.** The Maven registry is repository-scoped (checked against GitHub's documentation after the first country run saw the parent as absent): a package inherits the permissions of the repository that published it, there is no per-package access grant for Maven (unlike the container and npm registries), so packages of a private repository are readable by no other repository's workflow token, and a classic PAT in every consumer was the alternative. Packages of the public `NiordOrg/niord` are readable with any token — the country repositories' own `GITHUB_TOKEN` included — **confirmed 2026-10-06: `niord-dk` and `niord-gl` resolved `niord-parent` and `niord-base` 4.0.56 from it with their own tokens and ran their suites green** — and cost no storage; developers still need a one-time token with `read:packages` in `settings.xml`. The build runs in a job with no environment and no login; the `packages` job, which compares the finished files with the build job's hashes and runs nothing the build made, and `web-publish` write with a machine user's publish-only token, `NIORD_PUBLISH_TOKEN` (the user in the variable `NIORD_PUBLISH_USER`), of the `publish` environment, and `retract-version.yml` deletes every one of these packages, `niord-local-run` and `niord-country-kit` included, with its delete-only `NIORD_DELETE_TOKEN` of the `retract` environment; both environments, like `harbor`, allow deployments from `main` only, and both tokens are rotated at the repository move and yearly. Versions up to 4.0.54 are in this repository's registry |
| the source zip's, the kit's and the parent pom's sha256 records and a copy of each zip | the GitHub release on `v4.0.<run>` in the base product's repository (notes line `<sha256>  niord-fe-src-<version>.zip`, from KM-3 a second line `<sha256>  niord-country-kit-<version>.zip`, since 2026-12-29 a third, `<sha256>  niord-parent-<version>.pom`, which the Base bump workflow compares before Maven reads the new parent, each checked in its own folder, then from P8a a sentence naming the version's Maven packages, not in that shape, which a release made by hand from a failure summary leaves out, as no reader needs it; both zips as assets; made by the tag job with the workflow token after the tag) | a country's first pin (§5 step 2 of [`docs/fe-country-split-plan.md`](../../../docs/fe-country-split-plan.md)) and Frontend CI's upgrade test, which reads the asset with its own `contents: read` token |
| language packs `niord-lang-<lang>` | public GHCR, `ghcr.io/<owner>/niord-lang-<lang>:<n>` (`<owner>` the home country's GitHub owner, `sifa-dk` for DK and GL), each published by its home country's `pack.yml` with that repository's own token (R13; the first, `niord-lang-da`, in P5) | every country naming the pack, pinned by digest, read anonymously |
| the generic container image and the OCI Helm chart | the private container registry of the Danish and Greenland deployments (`publish.yml`'s `harbor` job) | those deployments; a country's own image is built and pushed by its own pipeline |
| curated OSS releases (occasional, e.g. `4.1.0`) | Maven Central | outside Niord adopters — trivial to cut, since every build is already release-grade; a "release" is a curated tag |
| chart (optional mirror) | public ghcr.io | the community — supports the "see how it's run" goal |

**Local cross-repo development:** `mvn install -Drevision=local` in `niord`, point the country build at `local`; the frontend side is a country's set-up against a locally built source zip (`country-kit/README.md`, *Local sources*). The one ergonomic tax of splitting the current monorepo.

---

## 4. Propagation: bump pull requests

*Since 2026-11-03 the countries' leg is the Niord base bump app: the `bump` job of the base product's `publish.yml` opens `base-bump/<version>` or moves the one open app PR in each country that installed the app (being built as F8, [`docs/fe-country-split-plan.md`](../../../docs/fe-country-split-plan.md) §4.11 rule 6 and §4.12; the reasons in [`docs/renovate-plan.md`](../../../docs/renovate-plan.md) §0b). How a deployment takes a country's image moved to the deployment documents on 2026-12-16. Until 2026-11-03 this section was "Renovate everywhere".*

How a version reaches a country:

```
niord main merge ──publish──▶ GH Packages 4.0.126 + chart and generic image
        │
        ├─▶ the Niord base bump app's PR in niord-dk "Base bump to 4.0.126" ─ never merged by the app
        │        (minutes after the publish; moved to each newer one)
        └─▶ the Niord base bump app's PR in niord-gl (same)                ─ never merged by the app
                 (minutes after the publish; moved to each newer one)
                 └─▶ the country's Base bump workflow, then country CI; a person's merge, or, where the
                     country switched it on, the workflow's own merge of a green bump that asks for
                     nothing, which dispatches Image for the tested tree → the country's registry
```

- **Bump-PRs, not direct triggers:** each country repo carries an exact, auditable record of which generic version it runs, and a generic version that breaks a country's tests **never lands** — that country stays one version behind with a red PR explaining why.
- **Never automerged, at every publish** (the owner, 2026-10-19, 2026-10-25, 2026-11-01 and 2026-11-03): a person merges a country's bump PR. The app opens it at every publish and moves the open one to each newer version, so a country's Base bump workflow and CI run after every publish (the cost, measured on DK's bump PR as wall time: [`implementation-plan.md`](implementation-plan.md), Phase 2); the review and the merge are the human gate. Until 2026-11-03 the cadence was weekly, security bumps at once. **Green means no task:** the upgrade report is posted on the PR, every needed action is a failing check or an unticked box in the Base bump workflow's comment, with the status `niord/upgrade-actions` red while one is open (the app rewrites the description), and a release folder's import stays a human decision (the Base bump workflow built 2026-11-02; `docs/fe-country-split-plan.md` §4.11). **Superseded in part (the owner, 2026-12-04):** a country that sets its repository variable `NIORD_BUMP_AUTO_MERGE` to `true` lets its own Base bump workflow merge a bump whose CI is green and whose comment asks for nothing (no box, set-up passed, no first pin of a pack), the branch holding only the bump's files and commits; Image is then dispatched for the merge commit and builds it only when its tree is the one CI tested. Off by default; the app never merges (`country-kit/README.md`, _Merging a green bump_).
- **The lock's base pin** (the owner, 2026-10-25): the app's `<parent>` PR moves the pom but not the lock's base pin `{version, sha256}` in `fe/niord-pins.lock.json`, which set-up then refuses, so each country's Base bump workflow commits the pin on the `base-bump/` branch before set-up runs, once release v<version>'s notes confirm the hashes, and moves the pinned language packs to each home's newest pack in the same commit (built 2026-11-02; the pack refresh with F8; `docs/fe-country-split-plan.md` §4.11, §4.12).

---

## 5. CI pipelines per repo

| Repo | On pull request | On merge to `main` |
|---|---|---|
| `niord` | units (minutes) | **full suite incl. integration tests, sharded 6–8 ways** (Testcontainers Postgres/PostGIS + Keycloak; GitHub-hosted runners run Docker fine) → publish jars + the source zip + chart + tag. Test-then-publish: a published version has passed everything. |
| a country repository (`niord-dk`, `niord-gl`) | country units + **full country IT suite** — this same check must be green before a person merges the base bump pull request; the app's PRs mean nobody waits on it | build its images and push them to its own registry |

- **Public repos ⇒ free GitHub Actions minutes**, which is why sharding the IT suite costs nothing here. A private country repository pays for its own runs.
- **Break-glass path:** a manual `workflow_dispatch` in `niord` publishes after units only (clearly labeled, ITs still run and report async), from `main` only. For the "prod is down" day; not for routine use.
- **A publish that fails in the GitHub Packages upload** (seen 2026-11-04, during a GitHub incident: 4.0.129, 4.0.131, 4.0.133 and 4.0.134 stopped on a 409 or a 500 on the first file whose acknowledgement was lost, the file itself stored) leaves a partial version in Packages and no release, tag, images or bump; nothing downstream sees it. A retry under the same number meets its own leftover file and 409s for real, so the recovery is a fresh number: the next merge's publish, or the break-glass dispatch once GitHub's status page reads clear (4.0.135 that day, which carried the four failed merges' content). The partial versions stay as harmless leftovers.
- **Expected latency, machine time only:** merge in `niord` → a published version and the bump pull requests in **~10–15 min** (PR feedback itself stays at minutes — units). If measured latency grates in practice, the fallback is publish-after-units with the IT result gating what a deployment takes — a workflow-order change, not an architecture change.

---

## 6. Cluster, Argo CD, and the deploy repo

Moved on 2026-12-16 to the deployment documents of the Danish and Greenland deployments (a private repository; [`README.md`](README.md), *Ownership*). The base product's chart serves them in one shape: one release per
country, with every component, in a namespace of its own ([`be/k8s/README.md`](../../k8s/README.md)).

---

## 7. Environments: permanent, ephemeral, and the promote button

Moved on 2026-12-16 to the same documents. One rule of it binds every change to the base product's schema, and stays here:

A deployment is rolled back by going back to the version before it, with no change to its database. This works because of the roll-forward-only migration policy — which imposes one discipline on the team: **schema changes must stay backward-compatible for one version window** (expand/contract migrations), so version N−1 code runs against version N schema during rollout and after a revert.

---

## 8. Secrets

The deployments' secrets moved on 2026-12-16 to the same documents. The base product's own are the release's: the
publish, delete and bump-app credentials and the registry robot, each a secret of a GitHub environment that allows
`main` only, listed in the header of [`publish.yml`](../../../.github/workflows/publish.yml) (*Secrets*).

---

## 9. Prod snapshots & backups

Moved on 2026-12-16 to the same documents. What the base product gives them: every durable file is a row of the
database, so a dump of the database is the whole backup
([`docs/repo-files-in-database-plan.md`](../../../docs/repo-files-in-database-plan.md)).

---

## 10. End-to-end walkthroughs

Moved on 2026-12-16 to the same documents, with `intended-use.md`.

---

## 11. Open items & host verification checklist

The checklist for the cluster's host moved on 2026-12-16 to the deployment documents.

**Internal open decisions:**

- [x] **One owner per document** — decided 2026-12-07, done 2026-12-16: the base product keeps the design of its own release, and the deployment of Denmark and Greenland is described and owned by their private deployment repository. From 2026-09-22 until then this repository owned all of it and the deployment repository held copies.
- [x] **`niord-app`:** `niord` publishes a generic image from it (§2.1, decided 2026-09-22); no jar.
- [x] **FE image story — decided 2026-09-26: the FE bundle served by the BE image**, as the old Niord served its UI. Each deployable image carries its country's production build of the administration app (`niord-app-en` the base build from `publish.yml`'s `web` job, a country's image its own build from its pipeline) and the backend serves it at `/` (`WebAppConfig`); Keycloak stays at `/auth` on the same origin. Rejected: one nginx image per country (`niord-dk-fe`, `niord-gl-fe`) — one more image and chart component per country for no gain. What follows is the text of the open item: The local chart already fronts everything with nginx on one origin; the `/auth` single-origin constraint (deploy-repo values comments) holds either way for the backend's relative `authServerUrl` default (`KeycloakIntegrationService.resolveAuthServerUrl`), unless the deployment sets an absolute one. The backend's `adminAppUrl` setting stays empty when the administration app is served at `/` of the backend's origin, and names the app otherwise (message links, the redirect of `/`; `be/README.md`).
- [ ] Security audit of the country content before it is public — **before the three repositories go public together, after the split** (2026-10-06: they stay private until then). In scope: the backend country modules *and* the frontend country folders, in the country repositories since the country split's P5 and P6 and in the earlier private repository's history, and the history `niord` keeps if it is that repository renamed. A content scan on 2026-10-06 (hostnames, addresses, credential words, the base-data archive) found public agency addresses and sites in the PDF and mail templates (`efs@dma.dk`, `brs.dk`, …), the local-profile password `niord`, and nothing else — no environment hostnames, no credentials, no personal data; the audit is small.
- [x] **GitHub organisation and names of the three code repositories — decided 2026-10-06:** the product goes to **`NiordOrg/niord`**, the open source project's existing home (today the legacy Niord, last pushed 2026-09-24), and the two installations stay in SIFA-DK as **`SIFA-DK/niord-dk`** and **`SIFA-DK/niord-gl`**. The split starts with the earlier private repository retained as the product repository; the move to `NiordOrg` is a later step that is not scheduled. *(2026-11-03: the move is a fresh repository with no history, not a transfer; the SIFA-DK repositories stay private for the history, and the country repositories start fresh too, their new homes to decide; the set-up to redo is the implementation plan's step D (b).)* *(2026-11-17, the owner: the new repository is **`NiordOrg/niord4`**, public from its first commit, and not `NiordOrg/niord`, which stays the legacy Niord and the packages' registry; the versions go on from 4.0.182. The country repositories stay where they are for now. Implementation plan, step D.)* The packages go to `NiordOrg/niord`'s registry already (§3), so `github.repository` in `be/pom.xml` and the URL the country poms read are final; what changes at the move is the image source labels and the deploy repo's provenance lines. Still to settle, before the move: *how* the product repository becomes `NiordOrg/niord` — a repository transfer (keeps issues, pull requests, settings; GitHub redirects the old name; whether repository-scoped packages and the `harbor` environment with its secrets survive a transfer across organisations is the check to make) or a push of the history into the existing repository with the legacy content archived first. The country directories leave the generic repository in an ordinary commit; only the two country repositories are made with `git filter-repo`.

What was built in which order is in [`implementation-plan.md`](implementation-plan.md).
