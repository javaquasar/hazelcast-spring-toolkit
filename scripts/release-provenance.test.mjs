import assert from 'node:assert/strict';
import { execFileSync } from 'node:child_process';
import { mkdtempSync, rmSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import test from 'node:test';
import {
    assertReleaseTag, assertRemoteFirstParent, listReleaseRefs, parseRemoteRefs, verifyReleaseProvenance
} from './release-provenance.mjs';

const sha = letter => letter.repeat(40);
const version = '0.59.0';
const candidate = sha('a');
const head = sha('b');
const tree = sha('c');
const repo = { id: 100, full_name: 'owner/toolkit' };
const fork = { id: 101, full_name: 'contributor/toolkit' };
const base = { repo, ref: 'main' };
const prHead = { repo: fork, ref: 'finish-release', sha: head };
const pull = { number: 42, merge_commit_sha: candidate, merged_at: '2026-01-11T00:00:00Z', base, head: prHead };
const workflowJobs = {
    'integration-tests.yml': ['Run integration tests'],
    'hazelcast-compatibility.yml': [
        'Fenced lock experiment (Community)', 'stage', 'Rehearse final coordinates without signing',
        'Maven starter consumers', 'java-api', 'configuration-metadata', 'boot4-aot',
        'Boot 4 catalog / build A', 'Boot 4 catalog / build B', 'Compare independent Boot 4 catalog builds',
        'Boot 3 tracing / Hazelcast 5.5.0', 'Boot 3 tracing / Hazelcast 5.6.0',
        'Lookup JMH smoke', 'Hazelcast 5.7 baseline', 'compatibility-policy',
        ...[2, 3, 4].flatMap(boot => [
            'Historical upgrade and direct rollback / Boot ' + boot,
            ...['5.7.0', '5.6.0', '5.5.0'].map(hz => `consumer (${boot}, ${hz})`)
        ])
    ]
};

function fixture() {
    const options = {
        version, projectVersion: version, repository: repo.full_name, expectedSha: candidate,
        event: 'workflow_dispatch', eventSha: candidate, ref: 'refs/heads/main'
    };
    const runs = Object.fromEntries(Object.keys(workflowJobs).map((name, i) => [name, [{
        id: 200 + i, run_attempt: 2, status: 'completed', conclusion: 'success',
        path: '.github/workflows/' + name, event: 'pull_request', repository: repo,
        head_repository: fork, head_sha: head, head_branch: prHead.ref,
        pull_requests: [{ number: 42, base: { ref: 'main', repo: { id: repo.id } }, head: {
            sha: head, ref: prHead.ref, repo: { id: fork.id }
        } }]
    }]]));
    const jobs = Object.fromEntries(Object.entries(workflowJobs).map(([name, names], i) => [200 + i,
        names.map(name => ({
            name, run_id: 200 + i, run_attempt: 2, head_sha: head, status: 'completed', conclusion: 'success',
            steps: ['Verify the tested revision', 'Run selected suite', 'Retain tracing results',
                'Require executed test kit container case'].map(name => ({ name, conclusion: 'success' }))
        }))
    ]));
    const state = {
        tags: '', checkout: candidate, mainHistory: [sha('d'), candidate], prs: [pull],
        details: { ...pull, merged: true }, headTree: tree, jobs, runs, calls: []
    };
    const git = (...args) => {
        state.calls.push(args.join(' '));
        if (args[0] === 'ls-remote') return state.tags;
        if (args.join(' ') === 'rev-parse --is-shallow-repository') return 'false';
        if (args.join(' ') === 'rev-parse --verify HEAD') return state.checkout;
        if (args.join(' ') === 'rev-parse --verify FETCH_HEAD^{commit}') return state.mainHistory[0];
        if (args.join(' ') === `rev-parse --verify ${candidate}^{tree}`) return tree;
        if (args[0] === 'fetch') return '';
        if (args[0] === 'rev-list') return state.mainHistory.join('\n');
        assert.fail('Unexpected git request: ' + args.join(' '));
    };
    const api = (path, paginate) => {
        state.calls.push(path);
        const prefix = 'repos/' + repo.full_name;
        if (path === `${prefix}/commits/${candidate}/pulls?per_page=100`) {
            assert.ok(paginate);
            return state.prs.length ? state.prs.map(pr => [pr]) : [[]];
        }
        if (path === `${prefix}/commits/${head}/pulls?per_page=100`) return [state.associations ?? [pull]];
        if (path === `${prefix}/pulls/42`) return state.details;
        if (path === `${prefix}/git/commits/${head}`) return { sha: head, tree: { sha: state.headTree } };
        const runRequest = /\/actions\/workflows\/([^/]+)\/runs\?event=pull_request&head_sha=([a-f0-9]+)&per_page=100$/.exec(path);
        if (runRequest) {
            assert.ok(paginate);
            assert.equal(runRequest[2], head);
            const workflow_runs = state.runs[runRequest[1]];
            return [{ total_count: workflow_runs.length, workflow_runs }];
        }
        const runCheck = /\/actions\/runs\/(\d+)$/.exec(path);
        if (runCheck) {
            const run = Object.values(state.runs).flat().find(run => run.id === Number(runCheck[1]));
            return { ...run, ...state.updatedAttempt };
        }
        const jobRequest = /\/actions\/runs\/(\d+)\/attempts\/2\/jobs\?per_page=100$/.exec(path);
        assert.ok(jobRequest && paginate, 'Unexpected API request: ' + path);
        const jobs = state.jobs[jobRequest[1]];
        // A later page must contribute to the set of required jobs.
        return [jobs.slice(0, 1), jobs.slice(1)].map(page => ({ total_count: jobs.length, jobs: page }));
    };
    return { state, verify: changes => verifyReleaseProvenance({ ...options, ...changes }, { git, api }) };
}

test('ordinary dispatch pins a reviewed candidate even when remote main advances', () => {
    const { verify, state } = fixture();
    const evidence = verify();
    assert.equal(evidence.candidate, candidate);
    assert.equal(evidence.main, state.mainHistory[0]);
    assert.deepEqual(evidence.pullRequest, { number: 42, head, tree });
    assert.deepEqual(evidence.workflows, [
        { path: '.github/workflows/integration-tests.yml', runId: 200, attempt: 2 },
        { path: '.github/workflows/hazelcast-compatibility.yml', runId: 201, attempt: 2 }
    ]);
});

test('unsupported identities fail before accessing remote evidence', () => {
    for (const changes of [
        { ref: 'refs/heads/feature' }, { expectedSha: '' }, { expectedSha: candidate.slice(0, 12) },
        { expectedSha: sha('d') }, { eventSha: sha('d') }, { projectVersion: `${version}-SNAPSHOT` },
        { projectVersion: '0.58.0' }, { version: '0.59.1' },
        { event: 'push', ref: `refs/heads/v${version}` }, { event: 'pull_request' },
        { historical: version }
    ]) {
        const { verify, state } = fixture();
        assert.throws(() => verify(changes));
        assert.ok(state.calls.every(call => call === 'rev-parse --verify HEAD'));
    }
    const { verify, state } = fixture();
    state.checkout = sha('e');
    assert.throws(() => verify(), /Checkout/);
    assert.deepEqual(state.calls, ['rev-parse --verify HEAD']);
});

test('push requires the exact live tag and accepts lightweight and peeled annotated tags', () => {
    const { verify, state } = fixture();
    const ref = 'refs/tags/v' + version;
    const push = { event: 'push', ref, expectedSha: '' };
    assert.throws(() => verify(push), /pushed release tag.*missing/i);
    state.tags = sha('e') + '\t' + ref;
    assert.throws(() => verify(push), /tag.*another commit/i);
    state.tags = candidate + '\t' + ref;
    assert.equal(verify(push).tag, 'v' + version);
    state.tags = sha('e') + '\t' + ref + '\n' + candidate + '\t' + ref + '^{}';
    assert.equal(verify(push).candidate, candidate);
    assert.equal(verify({ ...push, eventSha: sha('e') }).candidate, candidate);
    assert.throws(() => verify({ ...push, eventSha: sha('d') }), /event SHA/);
});

test('requires a single exact merged PR to this main and the final head tree', () => {
    for (const [change, error] of [
        [s => { s.prs = []; }, /one merged PR/],
        [s => { s.prs = [pull, { ...pull, number: 43 }]; }, /one merged PR/],
        [s => { s.prs = [{ ...pull, base: { ...base, ref: 'feature' } }]; }, /one merged PR/],
        [s => { s.details = { ...s.details, merged: false }; }, /merged PR/],
        [s => { s.headTree = sha('e'); }, /tree.*differ/i]
    ]) {
        const { verify, state } = fixture();
        change(state);
        assert.throws(() => verify(), error);
    }
});

test('empty post-merge links require an unambiguous exact-head association', () => {
    const { verify, state } = fixture();
    for (const [run] of Object.values(state.runs)) run.pull_requests = [];
    assert.equal(verify().pullRequest.head, head);
    for (const associations of [[], [pull, { ...pull, number: 44 }], [{ ...pull, number: 44 }],
        [{ ...pull, head: { ...pull.head, sha: sha('e') } }]]) {
        state.associations = associations;
        assert.throws(() => verify(), /association/);
    }
});

test('rejects stale, manual, cancelled and ambiguous automatic CI runs', () => {
    for (const change of [
        run => { run.head_sha = sha('d'); }, run => { run.event = 'workflow_dispatch'; },
        run => { run.conclusion = 'cancelled'; }, run => { run.conclusion = 'skipped'; },
        run => { run.pull_requests[0].number = 43; }, run => { delete run.pull_requests; },
        run => { run.repository = fork; }, run => { run.path = '.github/workflows/other.yml'; },
        (run, runs) => { runs.push({ ...run, id: 999, conclusion: 'cancelled' }); }
    ]) {
        const { verify, state } = fixture();
        const runs = state.runs['integration-tests.yml'];
        change(runs[0], runs);
        assert.throws(() => verify(), /integration-tests\.yml/);
    }
});

test('rejects missing, skipped, duplicate or wrong-attempt required jobs and skipped suite execution', () => {
    for (const change of [
        s => { s.jobs[201].pop(); }, s => { s.jobs[201][0].conclusion = 'skipped'; },
        s => { s.jobs[201][0].run_attempt = 1; }, s => { s.jobs[201].push({ ...s.jobs[201][0] }); },
        s => { s.jobs[200][0].steps[1].conclusion = 'skipped'; }
    ]) {
        const { verify, state } = fixture();
        change(state);
        assert.throws(() => verify(), /required (job|step)/i);
    }
});

test('rejects a run when a newer attempt supersedes the verified jobs', () => {
    const { verify, state } = fixture();
    state.updatedAttempt = { run_attempt: 3, status: 'in_progress' };
    assert.throws(() => verify(), /integration-tests\.yml.*superseded/);
});

test('requires every existing upgrade job and the policy that checks retained reports', () => {
    for (const name of ['compatibility-policy', ...[2, 3, 4].map(boot =>
        `Historical upgrade and direct rollback / Boot ${boot}`)]) {
        const { verify, state } = fixture();
        state.jobs[201] = state.jobs[201].filter(job => job.name !== name);
        assert.throws(() => verify(), error => error.message.endsWith(`required job: ${name}`));
    }
});

test('fresh remote check rejects second-parent commits and rewrites from a shallow checkout', t => {
    const dir = mkdtempSync(join(tmpdir(), 'toolkit-provenance-'));
    t.after(() => rmSync(dir, { recursive: true, force: true, maxRetries: 5 }));
    const remote = join(dir, 'remote');
    const local = join(dir, 'local');
    const execGit = args => execFileSync('git', args, { cwd: dir, encoding: 'utf8', stdio: ['ignore', 'pipe', 'pipe'] }).trim();
    const inRemote = (...args) => execGit(['-C', remote, ...args]);
    const git = (...args) => execGit(['-C', local, ...args]);
    execGit(['init', '--bare', '--initial-branch=main', remote]);
    const emptyTree = inRemote('mktree');
    const object = (name, ...parents) => inRemote('-c', 'user.name=Fixture', '-c', 'user.email=fixture@example.test',
        'commit-tree', emptyTree, '-m', name, ...parents.flatMap(parent => ['-p', parent]));
    const root = object('root');
    const feature = object('feature', root);
    const merged = object('merge', root, feature);
    const advanced = object('advance', merged);
    inRemote('update-ref', 'refs/heads/main', advanced);
    execGit(['clone', '--no-local', '--depth=1', './remote', './local']);
    git('remote', 'set-url', 'origin', '../remote');
    assert.equal(git('rev-parse', '--is-shallow-repository'), 'true');
    assert.equal(assertRemoteFirstParent(merged, git), advanced);
    assert.throws(() => assertRemoteFirstParent(feature, git), /first-parent/);
    const readTag = () => parseRemoteRefs(listReleaseRefs(version, false, git));
    const tagRef = 'refs/tags/v' + version;
    inRemote('update-ref', tagRef, merged);
    assert.deepEqual(assertReleaseTag(readTag(), version, merged, 'push'), { id: merged, commit: merged });
    inRemote('update-ref', '-d', tagRef);
    inRemote('-c', 'user.name=Fixture', '-c', 'user.email=fixture@example.test',
        'tag', '-a', 'v' + version, merged, '-m', 'fixture');
    const annotated = inRemote('rev-parse', tagRef);
    assert.deepEqual(assertReleaseTag(readTag(), version, merged, 'push'), { id: annotated, commit: merged });
    inRemote('update-ref', '-d', tagRef);
    assert.throws(() => assertReleaseTag(readTag(), version, merged, 'push'), /pushed release tag.*missing/i);
    inRemote('update-ref', 'refs/heads/main', object('rewrite', root));
    assert.throws(() => assertRemoteFirstParent(merged, git), /first-parent/);
});
