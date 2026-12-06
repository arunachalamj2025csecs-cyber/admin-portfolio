// Vercel serverless function: publishes portfolio data to the public portfolio repo.
//
// POST /api/publish  { "data": {...portfolio data...}, "idToken": "<Google ID token>" }
//
// Flow:
//   1. Verify the Google ID token on the server (signature/expiry via Google's tokeninfo,
//      audience must be our OAuth client, email must be the owner's verified email).
//   2. Commit data/portfolio.json to the portfolio repo on GitHub.
//   3. Vercel auto-deploys the public portfolio site from that commit.
//
// Required environment variables (set in the admin project on Vercel):
//   GITHUB_TOKEN       fine-grained token with "Contents: Read and write" on the portfolio repo
//   GOOGLE_CLIENT_ID   OAuth client id used for Google Sign-In
//   ADMIN_EMAIL        the only Google account allowed to publish
// Optional:
//   PORTFOLIO_REPO     default: arunachalamj2025csecs-cyber/portfolio
//   PORTFOLIO_BRANCH   default: main
//   ADMIN_ORIGIN       default: * (set to your admin URL to restrict CORS)

const PORTFOLIO_REPO = process.env.PORTFOLIO_REPO || 'arunachalamj2025csecs-cyber/portfolio';
const PORTFOLIO_BRANCH = process.env.PORTFOLIO_BRANCH || 'main';
const DATA_FILE = 'data/portfolio.json';
const REQUIRED_KEYS = ['hero', 'about', 'skills', 'projects', 'experience', 'certifications', 'contact'];

function setCors(res) {
  res.setHeader('Access-Control-Allow-Origin', process.env.ADMIN_ORIGIN || '*');
  res.setHeader('Access-Control-Allow-Methods', 'POST, OPTIONS');
  res.setHeader('Access-Control-Allow-Headers', 'Content-Type');
}

function send(res, status, body) {
  res.status(status).json(body);
}

async function verifyGoogleIdToken(idToken) {
  const clientId = (process.env.GOOGLE_CLIENT_ID || '').trim();
  const owner = (process.env.ADMIN_EMAIL || '').trim().toLowerCase();
  if (!clientId || !owner) {
    throw new Error('Server is missing GOOGLE_CLIENT_ID or ADMIN_EMAIL');
  }
  if (!idToken) throw Object.assign(new Error('Sign in with Google before publishing.'), { status: 401 });

  const resp = await fetch(
    'https://oauth2.googleapis.com/tokeninfo?id_token=' + encodeURIComponent(idToken)
  );
  if (!resp.ok) throw Object.assign(new Error('Google sign-in expired. Please sign in again.'), { status: 401 });
  const info = await resp.json();

  const emailVerified = String(info.email_verified) === 'true';
  const email = String(info.email || '').toLowerCase();
  if (info.aud !== clientId || !emailVerified || email !== owner) {
    throw Object.assign(new Error('Access denied for this Google account.'), { status: 403 });
  }
  return email;
}

function validateData(data) {
  if (!data || typeof data !== 'object' || Array.isArray(data)) {
    throw Object.assign(new Error('Invalid data payload.'), { status: 400 });
  }
  for (const key of REQUIRED_KEYS) {
    if (!(key in data)) {
      throw Object.assign(new Error(`Missing "${key}" in data.`), { status: 400 });
    }
  }
}

async function commitToGitHub(json) {
  const token = process.env.GITHUB_TOKEN;
  if (!token) throw new Error('Server is missing GITHUB_TOKEN');

  const apiUrl = `https://api.github.com/repos/${PORTFOLIO_REPO}/contents/${DATA_FILE}`;
  const headers = {
    Authorization: `Bearer ${token}`,
    Accept: 'application/vnd.github+json',
    'User-Agent': 'portfolio-admin-publish',
    'X-GitHub-Api-Version': '2022-11-28',
  };

  // Find the current file's sha (required by GitHub when updating an existing file).
  let sha;
  const current = await fetch(`${apiUrl}?ref=${encodeURIComponent(PORTFOLIO_BRANCH)}`, { headers });
  if (current.ok) {
    sha = (await current.json()).sha;
  } else if (current.status !== 404) {
    throw new Error(`GitHub read failed (HTTP ${current.status})`);
  }

  const put = await fetch(apiUrl, {
    method: 'PUT',
    headers: { ...headers, 'Content-Type': 'application/json' },
    body: JSON.stringify({
      message: `Publish portfolio data (${new Date().toISOString()})`,
      content: Buffer.from(json, 'utf8').toString('base64'),
      branch: PORTFOLIO_BRANCH,
      ...(sha ? { sha } : {}),
    }),
  });
  if (!put.ok) {
    const detail = await put.text();
    throw new Error(`GitHub write failed (HTTP ${put.status}): ${detail.slice(0, 200)}`);
  }
  const result = await put.json();
  return result.commit && result.commit.sha;
}

module.exports = async (req, res) => {
  setCors(res);
  if (req.method === 'OPTIONS') return res.status(204).end();
  if (req.method !== 'POST') return send(res, 405, { error: 'Method not allowed' });

  try {
    const body = typeof req.body === 'string' ? JSON.parse(req.body || '{}') : (req.body || {});
    const { data, idToken } = body;

    await verifyGoogleIdToken(idToken);
    validateData(data);

    const commit = await commitToGitHub(JSON.stringify(data, null, 2) + '\n');
    return send(res, 200, { ok: true, commit });
  } catch (err) {
    return send(res, err.status || 500, { error: err.message || 'Publish failed' });
  }
};
