import assert from 'node:assert/strict';
import { execFileSync } from 'node:child_process';
import { mkdirSync, mkdtempSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import test from 'node:test';
import { planRelease, pushPlan, readRegistry } from './historical-release.mjs';

const version = '1.2.3';
const notes = '# Release Notes: v1.2.3\n## Compatibility\nJava 17\n## Verification\nTests passed.\n';
const tag = 'refs/tags/milestone/1.2.3';
const branch = 'refs/remotes/origin/release/1.2.3';

function fixture(t, snapshot = true) {
    const cwd = mkdtempSync(join(tmpdir(), 'toolkit-history-'));
    t.after(() => rmSync(cwd, { recursive: true, force: true }));
    const git = (...args) => execFileSync('git', args, { cwd, encoding: 'utf8' }).trim();
    git('init', '-q', '-b', 'main');
    git('config', 'user.name', 'Local test');
    git('config', 'user.email', 'test@example.org');
    git('config', 'commit.gpgsign', 'false');
    git('config', 'core.autocrlf', 'false');
    git('init', '--bare', '-q', 'origin.git');
    git('remote', 'add', 'origin', './origin.git');
    mkdirSync(join(cwd, 'docs/releases'), { recursive: true });
    writeFileSync(join(cwd, 'gradle.properties'), 'version=1.2.3' + (snapshot ? '-SNAPSHOT' : '') + '\nother=keep\n');
    writeFileSync(join(cwd, 'README.md'), 'original');
    if (!snapshot) writeFileSync(join(cwd, 'docs/releases/v1.2.3.md'), notes);
    git('add', 'gradle.properties', 'docs', 'README.md');
    git('commit', '-qm', 'Milestone');
    const sha = git('rev-parse', 'HEAD');
    writeFileSync(join(cwd, 'README.md'), 'later work');
    writeFileSync(join(cwd, 'docs/releases/v1.2.3.md'), notes);
    git('add', 'README.md', 'docs');
    git('commit', '-qm', 'Later development');
    const entry = { version, sha, status: 'unpublished' };
    const plan = (verify = false) => planRelease(cwd, entry, verify);
    return { git, plan, entry, cwd };
}

test('registry rejects unknown, ambiguous and non-final version requests', () => {
    const row = { version, sha: 'a'.repeat(40), status: 'unpublished' };
    const registry = rows => '```json\n' + JSON.stringify(rows) + '\n```';
    assert.deepEqual(readRegistry(registry([row])), [row]);
    for (const invalid of ['1.2.3-SNAPSHOT', '../1', '1.2.3\n', '01.2.3', '--help']) {
        assert.throws(() => readRegistry(registry([{ ...row, version: invalid }])));
    }
    assert.throws(() => readRegistry(registry([row, row])));
    assert.throws(() => readRegistry(registry([{ ...row, sha: 'main' }])));
});

test('preview never updates refs; atomic local preparation is repeatable and preserves source', t => {
    const { cwd, git, plan, entry } = fixture(t);
    const before = git('show-ref');
    const result = plan();
    assert.equal(git('show-ref'), before);
    assert.throws(() => plan(true), /missing/i);
    pushPlan(cwd, result);
    git('fetch', '-q', '--tags', 'origin');
    const candidate = plan(true).commit;
    assert.equal(git('rev-parse', tag), entry.sha);
    assert.equal(git('rev-parse', candidate + '^'), entry.sha);
    assert.equal(git('show', candidate + ':gradle.properties'), 'version=1.2.3\nother=keep');
    assert.equal(git('show', candidate + ':README.md'), 'original');
    assert.equal(git('show', candidate + ':docs/releases/v1.2.3.md'), notes.trim());
    assert.equal(git('show', 'HEAD:README.md'), 'later work');
    assert.equal(plan().commit, candidate);
    pushPlan(cwd, plan());
    assert.equal(git('rev-parse', branch), candidate);
    git('update-ref', branch, 'HEAD');
    assert.throws(() => plan(true), /candidate/i);
});

test('final source reuses its exact commit and accepts only matching tags', t => {
    const { git, plan, entry } = fixture(t, false);
    git('tag', 'v1.2.3', entry.sha);
    assert.equal(plan().commit, entry.sha);
    git('update-ref', tag, 'HEAD');
    assert.throws(() => plan(), /milestone/i);
});

test('refuse published entries, incorrect source versions and conflicting release tags', t => {
    const { git, plan, entry, cwd } = fixture(t);
    assert.throws(() => planRelease(cwd, { ...entry, status: 'published' }), /published/);
    assert.throws(() => planRelease(cwd, { ...entry, version: '1.2.4' }), /version/);
    git('tag', 'v1.2.3', entry.sha);
    assert.throws(() => plan(), /tag/i);
});
