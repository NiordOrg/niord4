# Repository-level plans and reviews

These are the plans and reviews that concern the repository as a whole, backend and frontend alike. Each
document holds its own decisions, steps and state; the documents of one half are under `be/docs/` and
`fe/docs/`.

- [security-review-2026-09.md](security-review-2026-09.md): the security review: every finding's status, the
  deferred and accepted ones.
- [image-split-plan.md](image-split-plan.md): the deployable images: a reproducible dependency layer, then names
  without `-be`.
- [gateway-api-plan.md](gateway-api-plan.md): the stopped Gateway API move and its rollback.
- [renovate-plan.md](renovate-plan.md): a self-hosted Renovate for the GitLab devops repos, decided against and
  kept as the record; its §0b, the countries' bump, superseded by the Niord base bump app.
- [pipeline-latency-plan.md](pipeline-latency-plan.md): the PR-to-staging chain timed, and what shortens it.
- [fe-country-split-plan.md](fe-country-split-plan.md): the frontend country split: a country-unaware base
  product, country repositories building from a published source zip, language packs with a home country each;
  in the section numbers the code cites.
- [code-data-config-plan.md](code-data-config-plan.md): a repository change only adds inert keys a deployment
  never had and never changes or deletes its data; anything an operator can edit in admin (every template,
  script and report) is data that arrives by bootstrap or a sysadmin's import; no reload, no reset; in the
  section numbers the code cites.
- [feature-branch-deploy-plan.md](feature-branch-deploy-plan.md): preview builds of any branch on staging and
  `test-<name>` environments, never prod; a non-local environment's existing data is touched only on a human's
  explicit say-so; prod promotes a named main version that ran on staging.
- [repo-files-in-database-plan.md](repo-files-in-database-plan.md): every durable file the backend keeps is a
  row in PostgreSQL, the application's volume is a cache nothing backs up, and the database is the one thing to
  back up.
- [sea-chart-tile-cache-plan.md](sea-chart-tile-cache-plan.md): the sea-chart (WMS) tiles cached by the
  backend's WMS proxy on the application's volume, for logged-in users only, off until a country switches it on.
- [public-site-deploy-plan.md](public-site-deploy-plan.md): the public site as the base chart's `info`
  component, on a host and an Ingress of its own; staging and test environments only.
- [database-user-plan.md](database-user-plan.md): the application connects to its database as a user that owns
  it and is not a superuser.
- [accessibility-findings.md](accessibility-findings.md): the accessibility analysis: the legal scope, the state
  and the recommendations, and the first automated pass of the administration app.
- [accessibility-audit-public-site.md](accessibility-audit-public-site.md): the audit of the public site against
  WCAG 2.1 A and AA, and what remains for each country's build and for a person with a screen reader.
- [parallel-session-prompt.md](parallel-session-prompt.md): a prompt for a Claude session working in a parallel
  worktree, applied only when a session is told to follow it.
- [specifications/](specifications/README.md): where the external standards are obtained; none is kept here.
