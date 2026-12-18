// Serves a made-up Linear project and GitHub PRs in place of the real APIs.
const day = d => new Date(Date.parse('2026-12-18T12:00:00Z') - d * 86400000).toISOString();
const me = { isMe: true, displayName: 'Sam Rivera' };
const ppl = { sam: me, alex: { isMe: false, displayName: 'Alex Chen' }, priya: { isMe: false, displayName: 'Priya Nair' }, jordan: { isMe: false, displayName: 'Jordan Blake' } };
const states = { done: { name: 'Done', type: 'completed' }, review: { name: 'In Review', type: 'started' }, prog: { name: 'In Progress', type: 'started' }, todo: { name: 'Todo', type: 'unstarted' }, back: { name: 'Backlog', type: 'backlog' } };
const P = { id: 'proj-offline', name: 'Offline Mode', url: 'https://linear.app/acme/project/offline-mode', startedAt: day(53), targetDate: '2027-02-05' };
const M = [
  { id: 'ms-1', name: 'Local storage', sortOrder: 1, targetDate: '2026-11-27' },
  { id: 'ms-2', name: 'Sync engine', sortOrder: 2, targetDate: '2026-12-23' },
  { id: 'ms-3', name: 'Conflict handling', sortOrder: 3, targetDate: '2027-01-15' },
  { id: 'ms-4', name: 'Beta release', sortOrder: 4, targetDate: '2027-02-05' }];
// [n, title, milestone, state, who, created days ago, completed days ago, blocks, parent, pr]
const rows = [
  [101, 'Pick a storage engine for the device', 'ms-1', 'done', 'sam', 52, 45, [102, 103], null, null],
  [102, 'SQLite schema for notes and folders', 'ms-1', 'done', 'sam', 50, 38, [104, 105], null, 11],
  [103, 'Encrypt the local database at rest', 'ms-1', 'done', 'priya', 50, 30, [114], null, 12],
  [104, 'Migrations that run on app start', 'ms-1', 'done', 'alex', 45, 27, [106], 102, 14],
  [105, 'Read notes from the local store first', 'ms-1', 'done', 'sam', 44, 22, [107], 102, 15],
  [106, 'Clear the local store on sign out', 'ms-1', 'review', 'alex', 40, null, [], 104, 19],
  [107, 'Change log table for local edits', 'ms-2', 'done', 'sam', 38, 16, [108, 109], null, 17],
  [108, 'Push local changes in batches', 'ms-2', 'review', 'sam', 34, null, [110], 107, 21],
  [109, 'Pull changes since the last sync token', 'ms-2', 'review', 'jordan', 34, null, [110], 107, 22],
  [110, 'Retry with backoff when the network drops', 'ms-2', 'prog', 'sam', 30, null, [111, 120], null, 24],
  [111, 'Sync status in the toolbar', 'ms-2', 'prog', 'priya', 28, null, [125], null, 25],
  [112, 'Background sync on iOS', 'ms-2', 'todo', 'jordan', 27, null, [], null, null],
  [113, 'Background sync on Android', 'ms-2', 'todo', 'alex', 27, null, [], null, null],
  [114, 'Rotate the encryption key on password change', 'ms-2', 'todo', 'priya', 26, null, [], 103, null],
  [115, 'Detect edits to the same note on two devices', 'ms-3', 'prog', 'sam', 24, null, [116, 117, 118], null, 26],
  [116, 'Merge text edits line by line', 'ms-3', 'todo', 'sam', 22, null, [118], 115, null],
  [117, 'Keep both copies when a merge fails', 'ms-3', 'todo', 'jordan', 22, null, [118], 115, null],
  [118, 'Conflict screen that shows both versions', 'ms-3', 'todo', null, 20, null, [121], null, null],
  [119, 'Folder moves that cross a sync', 'ms-3', 'back', null, 18, null, [], null, null],
  [120, 'Load test sync with 10,000 notes', 'ms-3', 'todo', 'alex', 15, null, [121], null, null],
  [121, 'Beta build for internal testers', 'ms-4', 'todo', 'sam', 14, null, [122, 123], null, null],
  [122, 'Crash and sync error reporting', 'ms-4', 'todo', 'priya', 12, null, [124], null, null],
  [123, 'Help page on working offline', 'ms-4', 'back', null, 10, null, [124], null, null],
  [124, 'Release to the beta group', 'ms-4', 'back', 'sam', 8, null, [], null, null],
  [125, 'Offline banner on every screen', null, 'review', 'priya', 20, null, [], null, 27],
  [126, 'Settings toggle to turn sync off', null, 'done', 'jordan', 25, 9, [], null, 20],
  [127, 'Images in notes stay online only for now', null, 'todo', 'sam', 6, null, [], null, null],
  [128, 'Sync analytics events', null, 'back', null, 4, null, [], null, null],
  [129, 'App store listing for the beta', 'ms-4', 'todo', 'sam', 9, null, [], null, null],
  [130, 'Store screenshots of offline editing', 'ms-4', 'todo', 'sam', 9, null, [], 129, null],
  [131, 'Store description and keywords', 'ms-4', 'todo', 'jordan', 9, null, [], 129, null],
  [132, 'Privacy labels for synced data', 'ms-4', 'todo', 'priya', 8, null, [], 129, null],
  [133, 'Release notes for the beta', 'ms-4', 'done', 'alex', 9, 2, [], 129, null]];
const key = n => `APP-${n}`;
const slug = t => t.toLowerCase().replace(/[^a-z0-9]+/g, '-').slice(0, 30).replace(/-$/, '');
const issue = r => {
  const [n, title, ms, st, who, c, done, blocks, parent, pr] = r;
  return { id: `iss-${n}`, identifier: key(n), title, url: `https://linear.app/acme/issue/${key(n)}`,
    branchName: `${who ?? 'team'}/app-${n}-${slug(title)}`, state: states[st], assignee: who ? ppl[who] : null, project: { id: P.id },
    description: `${title}.\n\nPart of making the app work without a network.`,
    createdAt: day(c), updatedAt: day(done ?? Math.min(c, n % 3 === 0 ? 0 : 3)), completedAt: done == null ? null : day(done),
    projectMilestone: ms ? { id: ms } : null, parent: parent ? { identifier: key(parent) } : null,
    relations: { nodes: blocks.map(b => ({ type: 'blocks', relatedIssue: { identifier: key(b) } })) },
    inverseRelations: { nodes: [] },
    attachments: { nodes: pr ? [{ url: `https://github.com/acme/notes-app/pull/${pr}` }] : [] } };
};
const issues = rows.map(issue);
export const prs = Object.fromEntries(rows.filter(r => r[9]).map(r => {
  const [n, title, , st, who, c, done, , , pr] = r;
  const draft = st === 'prog', merged = st === 'done';
  return [pr, { url: `https://github.com/acme/notes-app/pull/${pr}`, number: pr, title, state: merged ? 'MERGED' : 'OPEN', isDraft: draft,
    createdAt: day(c - 3), mergedAt: merged ? day(done) : null, closedAt: merged ? day(done) : null,
    headRefName: issue(r).branchName, author: { login: (who ?? 'sam') + '-acme' }, repository: { nameWithOwner: 'acme/notes-app' },
    commits: { nodes: [{ commit: { statusCheckRollup: { state: pr === 24 ? 'FAILURE' : 'SUCCESS' } } }] } }];
}));
const reviews = [
  [31, 'Upgrade the image cache library', 'jordan', 'acme/notes-app'],
  [32, 'Share sheet extension for links', 'alex', 'acme/notes-app'],
  [207, 'Rate limit the sync endpoint per device', 'priya', 'acme/notes-api']].map(([n, title, who, repo]) => ({
  url: `https://github.com/${repo}/pull/${n}`, number: n, title, state: 'OPEN', isDraft: false, createdAt: day(2), mergedAt: null, closedAt: null,
  headRefName: `${who}/${slug(title)}`, author: { login: who + '-acme' }, repository: { nameWithOwner: repo },
  commits: { nodes: [{ commit: { statusCheckRollup: { state: 'SUCCESS' } } }] } }));
const other = { id: 'proj-onboarding', name: 'New user onboarding', state: 'planned' };
const json = body => new Response(JSON.stringify(body), { status: 200, headers: { 'content-type': 'application/json' } });
const real = globalThis.fetch;
globalThis.fetch = async (url, opts) => {
  const u = String(url);
  if (u.startsWith('https://api.linear.app/')) {
    const { query } = JSON.parse(opts.body);
    if (query.includes('assignedIssues')) return json({ data: { viewer: { assignedIssues: { nodes: [{ project: { ...P, state: 'started' } }, { project: other }] } } } });
    return json({ data: { project: { ...P, projectMilestones: { nodes: M }, issues: { pageInfo: { hasNextPage: false, endCursor: null }, nodes: issues } } } });
  }
  if (u.startsWith('https://api.github.com/')) {
    const { query } = JSON.parse(opts.body);
    const data = { rr: { nodes: reviews } };
    for (const part of query.split(/(?=\br\d+: repository\()/).slice(1)) {
      const alias = part.match(/^(r\d+)/)[1]; data[alias] = {};
      for (const [, a, n] of part.matchAll(/(p\d+): pullRequest\(number: (\d+)\)/g)) data[alias][a] = prs[n] ?? null;
    }
    return json({ data });
  }
  if (u.startsWith('http://') || u.startsWith('https://')) {
    if (!/^https?:\/\/(127\.0\.0\.1|localhost)/.test(u)) throw new Error('demo: no network: ' + u);
  }
  return real(url, opts);
};
