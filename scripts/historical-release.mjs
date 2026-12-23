import { execFileSync } from 'node:child_process';
import { appendFileSync, mkdtempSync, readFileSync, rmSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { pathToFileURL } from 'node:url';
import { readProjectVersion } from './resolve-release-version.mjs';
import { validateReleaseNotes } from './validate-release-notes.mjs';

const finalVersion = /^(0|[1-9]\d*)\.(0|[1-9]\d*)\.(0|[1-9]\d*)$/;

export function readRegistry(markdown) {
    const blocks = [...markdown.matchAll(/^```json\r?\n([\s\S]*?)^```\r?$/gm)];
    if (blocks.length !== 1) throw new Error('Expected one JSON release registry');
    const rows = JSON.parse(blocks[0][1]);
    if (!Array.isArray(rows) || !rows.length) throw new Error('Empty release registry');
    const versions = new Set();
    for (const { version, sha, status } of rows) {
        if (typeof version !== 'string' || !finalVersion.test(version) || versions.has(version)
            || typeof sha !== 'string' || !/^[0-9a-f]{40}$/.test(sha)
            || !['published', 'unpublished'].includes(status)) {
            throw new Error('Invalid or duplicate release registry entry');
        }
        versions.add(version);
    }
    return rows;
}

function git(cwd, args, options = {}) {
    return execFileSync('git', args, { cwd, encoding: 'utf8', ...options });
}

function refCommit(cwd, ref) {
    const result = git(cwd, ['for-each-ref', '--format=%(refname)', ref]);
    if (!result.split('\n').includes(ref)) return null;
    return git(cwd, ['rev-parse', '--verify', ref + '^{commit}']).trim();
}

// Use a disposable index so even previewing a different milestone leaves HEAD,
// the developer's index and the working tree untouched.
function snapshotCommit(cwd, sha, version, properties, notesPath, notes) {
    const dir = mkdtempSync(join(tmpdir(), 'toolkit-index-'));
    try {
        const date = git(cwd, ['show', '-s', '--format=%cI', sha]).trim();
        const env = { ...process.env, GIT_INDEX_FILE: join(dir, 'index') };
        for (const role of ['AUTHOR', 'COMMITTER']) {
            env['GIT_' + role + '_NAME'] = 'github-actions[bot]';
            env['GIT_' + role + '_EMAIL'] = '41898282+github-actions[bot]@users.noreply.github.com';
            env['GIT_' + role + '_DATE'] = date;
        }
        const run = (args, input) => git(cwd, args, { env, input }).trim();
        run(['read-tree', sha]);
        const updated = properties.replace(/^(version[ \t]*=[ \t]*)[^\r\n]+/m, (_, prefix) => prefix + version);
        if (readProjectVersion(updated) !== version) throw new Error('Cannot finalize snapshot version');
        for (const [file, content] of [['gradle.properties', updated], [notesPath, notes]]) {
            const blob = run(['hash-object', '-w', '--stdin'], content);
            run(['update-index', '--add', '--cacheinfo', '100644', blob, file]);
        }
        return run(['commit-tree', run(['write-tree']), '-p', sha, '-m', 'Prepare release ' + version]);
    } finally {
        rmSync(dir, { recursive: true, force: true });
    }
}

export function planRelease(cwd, { version, sha, status }, verify = false) {
    if (status !== 'unpublished') throw new Error('Already published: ' + version);
    const history = git(cwd, ['rev-list', '--first-parent', 'HEAD']).trim().split('\n');
    if (!history.includes(sha)) throw new Error('Source is not on first-parent history');
    const properties = git(cwd, ['show', sha + ':gradle.properties']);
    const sourceVersion = readProjectVersion(properties);
    if (sourceVersion !== version && sourceVersion !== version + '-SNAPSHOT') {
        throw new Error('Registry version does not match milestone version');
    }
    const notesPath = 'docs/releases/v' + version + '.md';
    const notes = git(cwd, ['show', (sourceVersion === version ? sha : 'HEAD') + ':' + notesPath]);
    const errors = validateReleaseNotes(version, notes);
    if (errors.length) throw new Error(errors.join('; '));
    const commit = sourceVersion === version ? sha : snapshotCommit(cwd, sha, version, properties, notesPath, notes);
    const milestone = refCommit(cwd, 'refs/tags/milestone/' + version);
    const candidate = refCommit(cwd, 'refs/remotes/origin/release/' + version);
    const released = refCommit(cwd, 'refs/tags/v' + version);
    if (milestone && milestone !== sha) throw new Error('Conflicting milestone tag');
    if (candidate && candidate !== commit) throw new Error('Conflicting release candidate branch');
    if (released && released !== commit) throw new Error('Conflicting release tag');
    if (verify && (!milestone || !candidate)) throw new Error('Missing milestone tag or candidate branch');
    return { version, sha, commit, milestone, candidate };
}

export function pushPlan(cwd, { version, sha, commit, milestone, candidate }) {
    const refs = new Map();
    if (!milestone) refs.set('refs/tags/milestone/' + version, sha);
    if (!candidate) refs.set('refs/heads/release/' + version, commit);
    if (!refs.size) return;
    // An empty lease requires that the ref still does not exist on the server.
    git(cwd, ['push', '--atomic', '--no-follow-tags',
        ...[...refs.keys()].map(ref => '--force-with-lease=' + ref + ':'),
        'origin', ...[...refs].map(([ref, id]) => id + ':' + ref)]);
}

function main() {
    const [, , mode, version] = process.argv;
    const cwd = process.cwd();
    const rows = readRegistry(readFileSync('docs/release-registry.md', 'utf8'));
    if (mode === 'check') {
        for (const row of rows.filter(row => row.status === 'unpublished')) {
            console.log(planRelease(cwd, row));
        }
        return;
    }
    if (!['preview', 'prepare', 'verify'].includes(mode)) throw new Error('Invalid preparation mode');
    const row = rows.find(row => row.version === version);
    if (!row) throw new Error('Unknown milestone');
    const plan = planRelease(cwd, row, mode === 'verify');
    if (mode === 'prepare') {
        if (process.env.GITHUB_REF !== 'refs/heads/main' || process.env.GITHUB_EVENT_NAME !== 'workflow_dispatch'
            || process.env.GITHUB_SHA !== git(cwd, ['rev-parse', 'HEAD']).trim()
            || process.env.EXPECTED_COMMIT !== plan.commit) {
            throw new Error('Preparation requires manual dispatch on main');
        }
        pushPlan(cwd, plan);
    }
    console.log(plan);
    if (mode === 'preview' && process.env.GITHUB_OUTPUT) {
        appendFileSync(process.env.GITHUB_OUTPUT, 'commit=' + plan.commit + '\n');
    }
}

if (process.argv[1] && import.meta.url === pathToFileURL(process.argv[1]).href) main();
