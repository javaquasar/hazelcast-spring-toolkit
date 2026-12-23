import assert from 'node:assert/strict';
import test from 'node:test';
import { reserveUpload } from './reserve-upload.mjs';

const commit = 'a'.repeat(40);
const version = '0.14.0';

test('a pending Portal deployment blocks a second upload even with 18 public 404s', async () => {
    let checks = 0;
    let reserved = false;
    const options = {
        request: async () => { checks++; return { status: 404 }; },
        refs: () => '',
        create: (ref, target) => {
            assert.equal(ref, 'refs/tags/central-upload/0.14.0');
            assert.equal(target, commit);
            if (reserved) throw new Error('Already reserved');
            reserved = true;
        }
    };
    await reserveUpload(version, commit, options);
    await assert.rejects(reserveUpload(version, commit, options), /Already reserved/);
    assert.equal(checks, 36);
});

test('a late conflicting tag or missing historical branch blocks reservation', async () => {
    const options = {
        request: async () => ({ status: 404 }),
        refs: () => 'b'.repeat(40) + '\trefs/tags/v0.14.0\n',
        create: () => assert.fail('must not reserve')
    };
    await assert.rejects(reserveUpload(version, commit, options), /tag/);
    await assert.rejects(reserveUpload(version, commit, {
        ...options, historical: true, source: commit, refs: () => ''
    }), /historical/);
    await assert.rejects(reserveUpload(version, commit, {
        ...options, request: async () => ({ status: 200 })
    }), /HTTP 200/);
});

test('accepts a matching annotated tag and pinned historical source and candidate', async () => {
    const source = 'c'.repeat(40);
    let called = false;
    await reserveUpload(version, commit, {
        request: async () => ({ status: 404 }),
        historical: true, source,
        refs: () => [
            'b'.repeat(40) + '\trefs/tags/v0.14.0',
            commit + '\trefs/tags/v0.14.0^{}',
            source + '\trefs/tags/milestone/0.14.0',
            commit + '\trefs/heads/release/0.14.0'
        ].join('\n'),
        create: () => { called = true; }
    });
    assert.ok(called);
});
