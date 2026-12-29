/**
 * What Maven is told of its downloads, be/.mvn/maven.config and be/.mvn/rrf/, read against the
 * poms: a wrong checksum is refused, each repository beside Maven Central is asked only for the
 * groups it is there for, and a filter names no group the backend does not use. A repository
 * declared without its filter file would be asked for every library Central lacks.
 *
 *   npm run test:guards      # from fe/
 */
import assert from 'node:assert/strict';
import fs from 'node:fs';
import path from 'node:path';
import { describe, it } from 'node:test';
import { fileURLToPath } from 'node:url';

const BE = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..', '..', 'be');
const read = (...parts) => fs.readFileSync(path.join(BE, ...parts), 'utf8').replaceAll('\r', '');
const pom = (...parts) => read(...parts).replace(/<!--[\s\S]*?-->/g, '');
/** The lines Maven reads of an options or filter file: no comment, no blank one. */
const entries = (...parts) =>
  read(...parts)
    .split('\n')
    .filter((line) => line.trim() && !line.startsWith('#'));

const repositories = [
  .../<repositories>([\s\S]*?)<\/repositories>/
    .exec(pom('pom.xml'))[1]
    .matchAll(/<repository>\s*<id>([^<]+)<\/id>/g),
].map((match) => match[1]);
const filterFile = (id) => `groupId-${id}.txt`;

describe("the backend's Maven options", () => {
  it('refuse a download with a wrong checksum and switch the repository filters on', () => {
    assert.deepEqual(entries('.mvn', 'maven.config'), [
      '--strict-checksums',
      '-Daether.remoteRepositoryFilter.groupId=true',
      '-Daether.remoteRepositoryFilter.groupId.basedir=${session.rootDirectory}/.mvn/rrf/',
    ]);
  });

  it('ask Maven Central first, and every other repository for its own groups only', () => {
    assert.equal(repositories[0], 'central');
    assert.ok(repositories.length > 1, repositories.join(', '));
    assert.deepEqual(
      fs.readdirSync(path.join(BE, '.mvn', 'rrf')).sort(),
      repositories.slice(1).map(filterFile).sort(),
    );
    for (const id of repositories.slice(1))
      assert.ok(entries('.mvn', 'rrf', filterFile(id)).length > 0, filterFile(id));
  });

  it("offer the product's own libraries to the one repository that has them", () => {
    const owner = (group) =>
      repositories.slice(1).filter((id) => entries('.mvn', 'rrf', filterFile(id)).includes(group));
    assert.deepEqual(owner('org.grad.secom'), ['grad']);
    assert.deepEqual(owner('com.github.NiordOrg'), ['jitpack.io']);
    assert.deepEqual(owner('com.github.NiordOrg.niord-xml-bindings'), ['jitpack.io']);
  });

  it('list the group of every library from grad and JitPack that a pom names, and no other group', () => {
    const used = new Set(
      [
        ...`${pom('pom.xml')}${pom('niord', 'pom.xml')}`.matchAll(/<groupId>([^<]+)<\/groupId>/g),
      ].map((match) => match[1].trim()),
    );
    for (const id of ['grad', 'jitpack.io'])
      for (const group of entries('.mvn', 'rrf', filterFile(id)))
        assert.ok(used.has(group), `${filterFile(id)}: no pom names ${group}`);
    // GeoTools' own dependencies come from osgeo as well, and no pom of ours names them.
    assert.ok(
      used.has('org.geotools') &&
        entries('.mvn', 'rrf', filterFile('osgeo')).includes('org.geotools'),
    );
  });
});
