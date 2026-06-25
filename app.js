/* ─────────────────────────────────────────────────────────────────────────────
   SecureVote · Advanced Multi-Module DSA Suite & Analytics Engine
   Core client-side script that integrates all 6 modules of the backend
   ───────────────────────────────────────────────────────────────────────────── */

const API = window.location.protocol === 'file:' ? 'http://localhost:8080/api' : '/api';

// Global state variables
let votersData = [];
let candidatesData = [];
let activeNetworkSource = 'HQ';
let highlightMST = false;
let hoveredNode = null;
let networkGraphData = null;
let networkMSTData = null;
let networkPathsData = null;
let networkSccData = null;
let btreeData = null;
let sortingBenchmarkData = null;

// Clock variables
const sessionStartTime = Date.now();

// Brand metadata for political parties
const PARTIES = {
    'Party A': { sym:'🌹', color:'#ef5c5c', fillCls:'fill-a', pctCls:'pct-a', voteCls:'text-red',  cardCls:'p-a', sub:'The Red Rose Alliance' },
    'Party B': { sym:'⚡', color:'#4d84f0', fillCls:'fill-b', pctCls:'pct-b', voteCls:'text-blue', cardCls:'p-b', sub:'The Blue Lightning Front' },
    'Party C': { sym:'🌿', color:'#3cc394', fillCls:'fill-g', pctCls:'pct-g', voteCls:'text-green', cardCls:'p-g', sub:'Greenwood Coalition' }
};
const getPartyMeta = name => PARTIES[name] || { sym:'🏛️', color:'#8c93b2', fillCls:'', pctCls:'', voteCls:'text-muted', cardCls:'', sub:'Independent' };

const getShortName = name => {
    if (name === 'North_Hub') return 'N-Hub';
    if (name === 'South_Hub') return 'S-Hub';
    if (name === 'Station_1') return 'St-1';
    if (name === 'Station_2') return 'St-2';
    if (name === 'Station_3') return 'St-3';
    return name;
};

// Graph Node placements for canvas rendering
const NODE_POSITIONS = {
    'HQ':        { x: 90,  y: 175 },
    'North_Hub': { x: 250, y: 75  },
    'South_Hub': { x: 250, y: 275 },
    'Station_1': { x: 450, y: 75  },
    'Station_2': { x: 450, y: 275 },
    'Station_3': { x: 610, y: 175 }
};

// DOM Helpers
const $ = id => document.getElementById(id);
const setText = (id, v) => { const e = $(id); if (e) e.textContent = v; };
const setHtml = (id, v) => { const e = $(id); if (e) e.innerHTML = v; };

/* ─────────────────────────────────────────────────────────────────────────────
   INITIALIZATION & TAB ROUTING
   ───────────────────────────────────────────────────────────────────────────── */
document.addEventListener('DOMContentLoaded', () => {
    initTabRouting();
    startClocks();
    initForms();
    initNetworkInteractivity();
    initFileOperations(); // Initialize CSV/JSON Import/Export & Scanner features
    
    // Initial fetch of data
    refreshAllData();
    
    // Start network graph pulse animations loop
    startAnimationLoop();
    
    // Auto-refresh standings every 10 seconds
    setInterval(refreshAllData, 10000);
});

function initTabRouting() {
    const navItems = document.querySelectorAll('.nav-item');
    const tabPanels = document.querySelectorAll('.tab-panel');
    const tabTitles = {
        'tab-dashboard': 'Overview & Real-time Standings',
        'tab-voters': 'Voter Registry (BST Audit & Fraud Lab)',
        'tab-candidates': 'Candidates Standings (Self-Balanced AVL)',
        'tab-indexing': 'Indexing & Multi-Way Range Queries Lab',
        'tab-network': 'Election Network Topology & Graph Routers',
        'tab-benchmarks': 'PostgreSQL Sorting Complexity Benchmarks',
        'tab-optimizers': 'Campaign Resource & Dynamic Programming Optimizers'
    };

    navItems.forEach(item => {
        item.addEventListener('click', () => {
            const tabId = item.getAttribute('data-tab');
            
            // Toggle active class on sidebar items
            navItems.forEach(nav => nav.classList.remove('active'));
            item.classList.add('active');
            
            // Toggle active class on panels
            tabPanels.forEach(panel => panel.classList.remove('active'));
            const activePanel = $(tabId);
            if (activePanel) activePanel.classList.add('active');
            
            // Update Topbar Title
            setText('current-tab-title', tabTitles[tabId] || 'SecureVote Dashboard');
            
            // Trigger tab-specific loads to refresh visualization structures
            handleTabChange(tabId);
        });
    });
}

function handleTabChange(tabId) {
    if (tabId === 'tab-voters') {
        renderVotersTree();
        renderVotersTable();
    } else if (tabId === 'tab-candidates') {
        renderCandidatesTree();
        fetchHeights();
    } else if (tabId === 'tab-indexing') {
        fetchBTree();
        renderRegionsArray();
    } else if (tabId === 'tab-network') {
        fetchNetworkData();
    } else if (tabId === 'tab-benchmarks') {
        renderSortingCharts();
    } else if (tabId === 'tab-optimizers') {
        runActivitySelection();
        runKnapsacks();
        runDpStringCalculations();
    }
}

function startClocks() {
    setInterval(() => {
        // System Clock (top right)
        setText('header-time', new Date().toLocaleTimeString('en-IN', { hour:'2-digit', minute:'2-digit', second:'2-digit' }));
    }, 1000);
}

/* ─────────────────────────────────────────────────────────────────────────────
   GLOBAL REFRESH & OVERVIEW DASHBOARD
   ───────────────────────────────────────────────────────────────────────────── */
async function refreshAllData() {
    try {
        const [votersRes, candidatesRes] = await Promise.all([
            fetch(`${API}/voters`).then(r => r.json()),
            fetch(`${API}/candidates`).then(r => r.json())
        ]);
        
        votersData = votersRes.voters || [];
        candidatesData = candidatesRes.candidates || [];
        
        // Render Dashboard views
        renderStatus(candidatesData);
        renderStandingsCards(candidatesData);
        renderDonut(candidatesData);
        renderTurnout(votersData);
        renderHeadToHead(candidatesData);
        
        // Populate voting booth form selectors
        populateBoothSelectors(candidatesData);
        
        // Fetch network graph details
        fetchNetworkData();
        
        // Update tree render areas if they are currently visible
        if ($('tab-voters').classList.contains('active')) {
            renderVotersTree();
            renderVotersTable();
        }
        if ($('tab-candidates').classList.contains('active')) {
            renderCandidatesTree();
            fetchHeights();
        }
    } catch(e) {
        console.error('Error refreshing global data:', e);
    }
}

function countUp(el, target, ms = 750) {
    if (!el) return;
    const start = performance.now();
    const targetVal = Number(target);
    if (isNaN(targetVal)) {
        el.textContent = target;
        return;
    }
    (function step(now) {
        const p = Math.min((now - start) / ms, 1);
        const ease = 1 - Math.pow(1 - p, 3);
        el.textContent = Math.round(targetVal * ease).toLocaleString();
        if (p < 1) requestAnimationFrame(step);
    })(performance.now());
}

function renderStatus(candidates) {
    const card = $('status-card');
    const total = candidates.reduce((s, c) => s + c.votes, 0);
    const sorted = [...candidates].sort((a, b) => b.votes - a.votes);

    if (total === 0) {
        setText('status-label', 'CURRENT STANDINGS');
        setText('status-title', 'Waiting for first ballot...');
        setText('status-desc', 'SQL database is empty. Cast a vote in the booth below to begin.');
        setText('s-pct', '0%');
        setText('s-votes', '0');
        setText('s-margin', '0');
        if (card) card.className = 'status-card s-waiting';
        return;
    }

    const leader = sorted[0];
    const meta = getPartyMeta(leader.name);
    const pct = ((leader.votes / total) * 100).toFixed(1);
    const margin = sorted.length > 1 ? leader.votes - sorted[1].votes : 0;
    const runner = sorted.length > 1 ? sorted[1].name : 'Runner Up';
    const tied = sorted.length > 1 && sorted[0].votes === sorted[1].votes;

    setText('status-label', tied ? '⚖️ TOO CLOSE TO CALL' : '🏆 CURRENT ELECTION LEADER');
    setText('status-title', tied ? 'All Parties Tied' : `${meta.sym} ${leader.name} leading`);
    setText('status-desc', tied ? 'Multiple parties share the top spot. High-stakes tie-breaker active.' : `Leading ${runner} by ${margin.toLocaleString()} ballots.`);
    setText('s-pct', pct + '%');
    
    countUp($('s-votes'), total);
    countUp($('s-margin'), margin);

    if (card) card.className = tied ? 'status-card s-tied' : 'status-card s-leading';
}

function renderStandingsCards(candidates) {
    const container = $('party-cards');
    if (!container) return;
    container.innerHTML = '';

    const sorted = [...candidates].sort((a, b) => b.votes - a.votes);
    const total = sorted.reduce((s, c) => s + c.votes, 0);

    sorted.forEach((c, i) => {
        const meta = getPartyMeta(c.name);
        const rank = i + 1;
        const pct = total === 0 ? '0.0' : ((c.votes / total) * 100).toFixed(1);
        
        const rankClass = rank === 1 ? 'rk-1' : rank === 2 ? 'rk-2' : 'rk-n';
        const leadBadge = rank === 1 && total > 0 ? `<span class="leading-chip">LEADING</span>` : '';

        const card = document.createElement('div');
        card.className = `party-card ${meta.cardCls}`;
        card.innerHTML = `
            <div class="pc-top">
                <div class="pc-left">
                    <div class="pc-rank ${rankClass}">${rank}</div>
                    <div>
                        <div class="pc-sym">${meta.sym} ${leadBadge}</div>
                        <div class="pc-name">${c.name}</div>
                        <div class="pc-sub">${meta.sub}</div>
                    </div>
                </div>
                <div class="pc-right">
                    <div class="pc-votes ${meta.voteCls}" id="live-vote-count-${i}">0</div>
                    <div class="pc-vlabel">votes received</div>
                </div>
            </div>
            <div class="pc-bot">
                <div class="bar-track">
                    <div class="bar-fill ${meta.fillCls}" id="live-bar-fill-${i}" style="width:0%"></div>
                </div>
                <div class="pc-pct ${meta.pctCls}">${pct}%</div>
            </div>
        `;
        container.appendChild(card);

        requestAnimationFrame(() => setTimeout(() => {
            const bar = $(`live-bar-fill-${i}`);
            if (bar) bar.style.width = `${pct}%`;
            countUp($(`live-vote-count-${i}`), c.votes);
        }, 80 * i));
    });
}

function renderDonut(candidates) {
    const canvas = $('donut-canvas');
    if (!canvas) return;
    const ctx = canvas.getContext('2d');
    const cx = 75, cy = 75, OR = 65, IR = 42;
    canvas.width = canvas.height = 150;
    ctx.clearRect(0, 0, 150, 150);

    const total = candidates.reduce((s, c) => s + c.votes, 0);
    const sorted = [...candidates].sort((a, b) => b.votes - a.votes);

    if (total === 0) {
        ctx.beginPath();
        ctx.arc(cx, cy, OR, 0, Math.PI * 2);
        ctx.strokeStyle = 'rgba(79, 86, 120, 0.2)';
        ctx.lineWidth = OR - IR;
        ctx.stroke();
        setText('donut-pct', '—');
        setHtml('donut-legend', '');
        return;
    }

    let currentAngle = -Math.PI / 2;
    const padding = 0.04;
    
    sorted.forEach(c => {
        const meta = getPartyMeta(c.name);
        const sliceAngle = (c.votes / total) * (Math.PI * 2 - padding * sorted.length);
        
        ctx.beginPath();
        ctx.arc(cx, cy, OR, currentAngle + padding/2, currentAngle + sliceAngle - padding/2);
        ctx.arc(cx, cy, IR, currentAngle + sliceAngle - padding/2, currentAngle + padding/2, true);
        ctx.closePath();
        ctx.fillStyle = meta.color;
        ctx.fill();
        
        currentAngle += sliceAngle;
    });

    setText('donut-pct', ((sorted[0].votes / total) * 100).toFixed(0) + '%');

    setHtml('donut-legend', sorted.map(c => {
        const meta = getPartyMeta(c.name);
        const pct = ((c.votes / total) * 100).toFixed(1);
        return `
            <div class="leg-row">
                <div class="leg-dot" style="background:${meta.color}"></div>
                <span class="leg-name">${meta.sym} ${c.name}</span>
                <span class="leg-pct" style="color:${meta.color}">${pct}%</span>
            </div>
        `;
    }).join(''));
}

function renderTurnout(voters) {
    const total = voters.length;
    const voted = voters.filter(v => v.hasVoted).length;
    const rate = total ? ((voted / total) * 100).toFixed(1) : 0;

    countUp($('t-reg'), total);
    countUp($('t-voted'), voted);
    setText('t-rate', rate + '%');

    const bar = $('t-bar');
    if (bar) requestAnimationFrame(() => { bar.style.width = `${rate}%`; });
}

function renderHeadToHead(candidates) {
    const partyA = candidates.find(c => c.name === 'Party A') || { votes: 0 };
    const partyB = candidates.find(c => c.name === 'Party B') || { votes: 0 };
    const total = partyA.votes + partyB.votes;

    const pA = total === 0 ? 50 : (partyA.votes / total) * 100;
    const pB = total === 0 ? 50 : (partyB.votes / total) * 100;
    
    setText('comp-pa', (total === 0 ? '0' : pA.toFixed(1)) + '%');
    setText('comp-pb', (total === 0 ? '0' : pB.toFixed(1)) + '%');

    const barA = $('comp-a');
    const barB = $('comp-b');
    if (barA) barA.style.width = `${pA}%`;
    if (barB) barB.style.width = `${pB}%`;
}

function populateBoothSelectors(candidates) {
    const select = $('booth-candidate-select');
    if (!select) return;
    
    const prevVal = select.value;
    select.innerHTML = '<option value="">-- Choose Candidate --</option>';
    
    candidates.forEach(c => {
        const opt = document.createElement('option');
        opt.value = c.name;
        opt.textContent = `${c.name} (${c.name in PARTIES ? PARTIES[c.name].sym : '🏛️'})`;
        select.appendChild(opt);
    });
    
    if (candidates.some(c => c.name === prevVal)) {
        select.value = prevVal;
    }
}

/* ─────────────────────────────────────────────────────────────────────────────
   VOTING BOOTH & GENERAL FORM SUBMISSION
   ───────────────────────────────────────────────────────────────────────────── */
function initForms() {
    // 1. Voting Booth Form
    const voteForm = $('vote-form');
    if (voteForm) {
        voteForm.addEventListener('submit', async e => {
            e.preventDefault();
            const voterId = parseInt($('booth-voter-id').value);
            const candidateName = $('booth-candidate-select').value;
            const feedback = $('booth-feedback');
            
            feedback.className = 'feedback-msg';
            setText('booth-feedback', 'Verifying voter registration keys...');
            
            try {
                const res = await fetch(`${API}/vote`, {
                    method: 'POST',
                    headers: { 'Content-Type': 'application/json' },
                    body: JSON.stringify({ voterId, candidateName })
                });
                const data = await res.json();
                
                if (res.ok && data.success) {
                    feedback.className = 'feedback-msg feedback-success';
                    setText('booth-feedback', `✅ Vote cast successfully for ${candidateName}! Ballot encrypted & SQL ledger synced.`);
                    voteForm.reset();
                    
                    // Re-draw voter ID card if currently displayed for this voter
                    const currentCardWrap = $('voter-id-card-wrap');
                    if (currentCardWrap && !currentCardWrap.classList.contains('hidden')) {
                        const cardId = parseInt($('vic-card-id').textContent);
                        if (cardId === voterId) {
                            const updatedVoter = votersData.find(v => v.id === voterId);
                            if (updatedVoter) {
                                updatedVoter.hasVoted = true;
                                updatedVoter.votedCandidate = candidateName;
                                generateVoterIDCard(updatedVoter);
                            }
                        }
                    }
                    
                    refreshAllData();
                } else {
                    feedback.className = 'feedback-msg feedback-error';
                    setText('booth-feedback', `❌ Rejected: ${data.error || 'Failed to submit ballot.'}`);
                }
            } catch(err) {
                feedback.className = 'feedback-msg feedback-error';
                setText('booth-feedback', '❌ Network error connecting to SQL server.');
            }
        });
    }

    // 2. Voter Registration Form
    const regForm = $('voter-reg-form');
    if (regForm) {
        regForm.addEventListener('submit', async e => {
            e.preventDefault();
            const id = parseInt($('reg-voter-id').value);
            const name = $('reg-voter-name').value;
            const region = $('reg-voter-region').value;
            const aadhaar = $('reg-voter-aadhaar').value;
            const feedback = $('voter-reg-feedback');
            
            feedback.className = 'feedback-msg';
            setText('voter-reg-feedback', 'Executing structural integrity & fraud check algorithms...');
            
            try {
                const res = await fetch(`${API}/voters`, {
                    method: 'POST',
                    headers: { 'Content-Type': 'application/json' },
                    body: JSON.stringify({ id, name, region, aadhaar })
                });
                
                if (res.ok) {
                    feedback.className = 'feedback-msg feedback-success';
                    setText('voter-reg-feedback', '✅ Voter successfully inserted into BST index & persistent DB ledger.');
                    
                    // Render and display Holographic Voter ID Card
                    const newVoter = { id, name, region, aadhaar, hasVoted: false, votedCandidate: 'None' };
                    generateVoterIDCard(newVoter);
                    
                    // Reset scanner elements if scanning was used
                    $('scanner-result-badge').classList.add('hidden');
                    
                    regForm.reset();
                    refreshAllData();
                } else {
                    const data = await res.json();
                    feedback.className = 'feedback-msg feedback-error';
                    setText('voter-reg-feedback', `❌ Fraud Alert: ${data.error || 'Duplicate record rejected.'}`);
                }
            } catch(err) {
                feedback.className = 'feedback-msg feedback-error';
                setText('voter-reg-feedback', '❌ Server connection failed.');
            }
        });
    }

    // 3. Voter Search Lab
    const btnSearch = $('btn-search-voter');
    if (btnSearch) {
        btnSearch.addEventListener('click', runVoterSearch);
    }

    // 4. Voter Delete Form
    const btnDelete = $('btn-delete-voter');
    if (btnDelete) {
        btnDelete.addEventListener('click', async () => {
            const id = parseInt($('delete-voter-id').value);
            const feedback = $('voter-delete-feedback');
            if (isNaN(id)) return;
            
            feedback.className = 'feedback-msg';
            setText('voter-delete-feedback', 'Processing node deletion...');
            
            try {
                const res = await fetch(`${API}/voters?id=${id}`, { method: 'DELETE' });
                if (res.ok) {
                    feedback.className = 'feedback-msg feedback-success';
                    setText('voter-delete-feedback', '✅ Record successfully de-registered and BST re-threaded.');
                    $('delete-voter-id').value = '';
                    
                    // Hide Voter ID Card if deleted voter is displayed
                    const currentCardWrap = $('voter-id-card-wrap');
                    if (currentCardWrap && parseInt($('vic-card-id').textContent) === id) {
                        currentCardWrap.classList.add('hidden');
                    }

                    refreshAllData();
                } else {
                    feedback.className = 'feedback-msg feedback-error';
                    setText('voter-delete-feedback', '❌ Deletion failed. Record may not exist.');
                }
            } catch(err) {
                feedback.className = 'feedback-msg feedback-error';
                setText('voter-delete-feedback', '❌ Connection error.');
            }
        });
    }

    // 5. Candidate Upsert Form
    const candUpsertForm = $('cand-upsert-form');
    if (candUpsertForm) {
        candUpsertForm.addEventListener('submit', async e => {
            e.preventDefault();
            const name = $('upsert-cand-name').value;
            const votes = parseInt($('upsert-cand-votes').value);
            const feedback = $('cand-upsert-feedback');
            
            feedback.className = 'feedback-msg';
            setText('cand-upsert-feedback', 'Upserting record and executing AVL balancing rotations...');
            
            try {
                const res = await fetch(`${API}/candidates`, {
                    method: 'POST',
                    headers: { 'Content-Type': 'application/json' },
                    body: JSON.stringify({ name, votes })
                });
                if (res.ok) {
                    feedback.className = 'feedback-msg feedback-success';
                    setText('cand-upsert-feedback', '✅ Candidate upserted successfully. AVL self-balanced standings updated.');
                    candUpsertForm.reset();
                    refreshAllData();
                } else {
                    feedback.className = 'feedback-msg feedback-error';
                    setText('cand-upsert-feedback', '❌ Operation failed.');
                }
            } catch(err) {
                feedback.className = 'feedback-msg feedback-error';
                setText('cand-upsert-feedback', '❌ Network error.');
            }
        });
    }

    // 6. Candidate Disqualify Form
    const btnDeleteCand = $('btn-delete-candidate');
    if (btnDeleteCand) {
        btnDeleteCand.addEventListener('click', async () => {
            const name = $('disqualify-cand-select').value;
            const feedback = $('cand-delete-feedback');
            if (!name) return;
            
            feedback.className = 'feedback-msg';
            setText('cand-delete-feedback', 'Disqualifying candidate & executing balancing rotations...');
            
            try {
                const res = await fetch(`${API}/candidates?name=${encodeURIComponent(name)}`, { method: 'DELETE' });
                if (res.ok) {
                    feedback.className = 'feedback-msg feedback-success';
                    setText('cand-delete-feedback', `✅ Candidate ${name} disqualified and removed from balanced standings.`);
                    refreshAllData();
                } else {
                    feedback.className = 'feedback-msg feedback-error';
                    setText('cand-delete-feedback', '❌ Operation failed.');
                }
            } catch(err) {
                feedback.className = 'feedback-msg feedback-error';
                setText('cand-delete-feedback', '❌ Network error.');
            }
        });
    }

    // 7. Voter Table filter
    const filterInput = $('voter-table-filter');
    if (filterInput) {
        filterInput.addEventListener('input', () => {
            renderVotersTable();
        });
    }
}

/* ─────────────────────────────────────────────────────────────────────────────
   DYNAMIC RECURSIVE TREE RENDERER (SVG)
   ───────────────────────────────────────────────────────────────────────────── */
function drawTreeSVG(svgId, rootNode, type = 'bst', highlightedNodeId = null, traversalPath = []) {
    const svg = $(svgId);
    if (!svg) return;
    svg.innerHTML = '';

    // Check if tree has nodes
    if (!rootNode || rootNode === 'null' || (typeof rootNode === 'object' && Object.keys(rootNode).length === 0)) {
        svg.innerHTML = `
            <text x="50%" y="50%" text-anchor="middle" fill="#4f5678" font-size="13" font-weight="600">
                Tree is Empty — Register records to generate visual layout
            </text>
        `;
        return;
    }

    const width = svg.clientWidth || 600;
    const height = svg.clientHeight || 320;
    const nodeRadius = 15;

    function getTreeDepth(node) {
        if (!node || node === 'null') return 0;
        return 1 + Math.max(getTreeDepth(node.left), getTreeDepth(node.right));
    }
    const maxDepth = getTreeDepth(rootNode);

    const nodesList = [];
    const linksList = [];

    function computeCoords(node, depth, xMin, xMax, parentX, parentY) {
        if (!node || node === 'null') return;

        const x = (xMin + xMax) / 2;
        const y = 35 + depth * (height - 70) / Math.max(maxDepth - 1, 1);

        const key = type === 'bst' ? node.id : node.name;
        const subtitle = type === 'bst' ? node.name : `${node.votes} votes`;
        const idStr = type === 'bst' ? String(node.id) : node.name;

        nodesList.push({ x, y, key, subtitle, idStr, nodeRef: node });

        if (parentX !== null && parentY !== null) {
            linksList.push({ x1: parentX, y1: parentY, x2: x, y2: y, srcId: parentX + '-' + parentY, destId: x + '-' + y });
        }

        computeCoords(node.left, depth + 1, xMin, x, x, y);
        computeCoords(node.right, depth + 1, x, xMax, x, y);
    }

    computeCoords(rootNode, 0, 30, width - 30, null, null);

    linksList.forEach(l => {
        const line = document.createElementNS("http://www.w3.org/2000/svg", "line");
        line.setAttribute("x1", l.x1);
        line.setAttribute("y1", l.y1);
        line.setAttribute("x2", l.x2);
        line.setAttribute("y2", l.y2);
        line.setAttribute("class", "tree-link");
        svg.appendChild(line);
    });

    nodesList.forEach(n => {
        const group = document.createElementNS("http://www.w3.org/2000/svg", "g");
        
        const circle = document.createElementNS("http://www.w3.org/2000/svg", "circle");
        circle.setAttribute("cx", n.x);
        circle.setAttribute("cy", n.y);
        circle.setAttribute("r", nodeRadius);
        
        let circleClass = "node-circle";
        if (n.idStr === String(highlightedNodeId)) {
            circleClass += " active";
        } else if (traversalPath.includes(n.idStr)) {
            circleClass += " highlight";
        }
        circle.setAttribute("class", circleClass);

        const title = document.createElementNS("http://www.w3.org/2000/svg", "title");
        title.textContent = `${n.key} (${n.subtitle})`;
        circle.appendChild(title);

        const text = document.createElementNS("http://www.w3.org/2000/svg", "text");
        text.setAttribute("x", n.x);
        text.setAttribute("y", n.y + 3.5);
        text.setAttribute("class", "node-text");
        
        let displayVal = String(n.key);
        if (displayVal.length > 5) displayVal = displayVal.substring(0, 4) + '..';
        text.textContent = displayVal;

        const sub = document.createElementNS("http://www.w3.org/2000/svg", "text");
        sub.setAttribute("x", n.x);
        sub.setAttribute("y", n.y + nodeRadius + 11);
        sub.setAttribute("class", "node-label");
        
        let displaySub = String(n.subtitle);
        if (displaySub.length > 11) displaySub = displaySub.substring(0, 9) + '..';
        sub.textContent = displaySub;

        group.appendChild(circle);
        group.appendChild(text);
        group.appendChild(sub);
        svg.appendChild(group);
    });
}

async function renderVotersTree(highlightId = null, path = []) {
    try {
        const res = await fetch(`${API}/voters`).then(r => r.json());
        if (res.tree) {
            drawTreeSVG('voter-tree-svg', res.tree, 'bst', highlightId, path);
        }
    } catch(err) {
        console.error('Error rendering voter BST tree:', err);
    }
}

async function renderCandidatesTree() {
    try {
        const res = await fetch(`${API}/candidates`).then(r => r.json());
        if (res.tree) {
            drawTreeSVG('candidate-tree-svg', res.tree, 'avl');
            populateDisqualifySelector(res.candidates || []);
        }
    } catch(err) {
        console.error('Error rendering candidate AVL tree:', err);
    }
}

function populateDisqualifySelector(candidates) {
    const select = $('disqualify-cand-select');
    if (!select) return;
    select.innerHTML = '<option value="">-- Select Candidate --</option>';
    candidates.forEach(c => {
        const opt = document.createElement('option');
        opt.value = c.name;
        opt.textContent = c.name;
        select.appendChild(opt);
    });
}

/* ─────────────────────────────────────────────────────────────────────────────
   VOTER BST AUDITS & SEARCH TESTS
   ───────────────────────────────────────────────────────────────────────────── */
async function runVoterSearch() {
    const input = $('search-voter-id');
    const panel = $('search-result-panel');
    if (!input || !panel) return;
    
    const id = parseInt(input.value);
    if (isNaN(id)) return;

    panel.classList.remove('hidden');
    setHtml('search-result-panel', 'Executing tree search...');

    try {
        const res = await fetch(`${API}/voters/search?id=${id}`);
        const data = await res.json();
        
        if (data.found) {
            const rec = data.record;
            setHtml('search-result-panel', `
                <div class="res-row">
                    <span>Voter Status:</span>
                    <span class="res-badge-success">Registered</span>
                </div>
                <div class="res-row">
                    <span>Name:</span>
                    <strong>${rec.name}</strong>
                </div>
                <div class="res-row">
                    <span>Region:</span>
                    <strong>${rec.region} Region</strong>
                </div>
                <div class="res-row">
                    <span>Aadhaar Card:</span>
                    <strong>${rec.aadhaar || 'N/A'}</strong>
                </div>
                <div class="res-row">
                    <span>Ballot Status:</span>
                    <strong>${rec.hasVoted ? 'Voted for ' + rec.votedCandidate : 'Not Voted'}</strong>
                </div>
                <div class="comp-count-alert">
                    ⚡ BST search checks (comparisons): ${data.comparisons}
                </div>
            `);
            
            // Highlight node and render Digital Voter Pass ID Card
            renderVotersTree(id);
            generateVoterIDCard(rec);
        } else {
            setHtml('search-result-panel', `
                <div class="res-row">
                    <span>Voter Status:</span>
                    <span class="res-badge-fail">Not Registered</span>
                </div>
                <p style="color:var(--sub); margin-top: 6px;">ID ${id} was not located in the BST node search path.</p>
                <div class="comp-count-alert" style="background:rgba(239,92,92,0.1); border-color:rgba(239,92,92,0.25); color:var(--red);">
                    🔍 Tree checks completed before fail: ${data.comparisons}
                </div>
            `);
            renderVotersTree();
        }
    } catch(err) {
        setHtml('search-result-panel', '❌ Error connecting to backend.');
    }
}

const traversalButtons = [
    { btnId: 'btn-audit-inorder', name: 'INORDER Audit (Sorted IDs)', endpoint: 'inorder' },
    { btnId: 'btn-audit-preorder', name: 'PREORDER Audit (Root First)', endpoint: 'preorder' },
    { btnId: 'btn-audit-postorder', name: 'POSTORDER Audit (Leaves First)', endpoint: 'postorder' },
    { btnId: 'btn-audit-levelorder', name: 'LEVEL-ORDER Audit (BFS Layer Order)', endpoint: 'levelorder' }
];

traversalButtons.forEach(audit => {
    const btn = $(audit.btnId);
    if (btn) {
        btn.addEventListener('click', async () => {
            const resultsBox = $('traversal-results-box');
            if (!resultsBox) return;
            
            resultsBox.classList.remove('hidden');
            setText('traversal-active-name', `${audit.name} - executing...`);
            setText('traversal-active-path', 'Querying path nodes from memory trees...');
            
            try {
                const res = await fetch(`${API}/voters/report`).then(r => r.json());
                const list = res[audit.endpoint] || [];
                
                if (list.length === 0) {
                    setText('traversal-active-path', 'Voter index is empty. No nodes to audit.');
                    return;
                }
                
                const pathStr = list.map(v => v.id).join(' ➔ ');
                const pathIds = list.map(v => String(v.id));
                
                setText('traversal-active-name', `✅ ${audit.name} Completed`);
                setText('traversal-active-path', pathStr);
                
                renderVotersTree(null, pathIds);
            } catch(err) {
                setText('traversal-active-path', '❌ Error running audit query.');
            }
        });
    }
});

function renderVotersTable() {
    const tbody = $('voter-table-body');
    const filterInput = $('voter-table-filter');
    if (!tbody) return;
    
    const filter = filterInput ? filterInput.value.toLowerCase().trim() : '';
    
    const filtered = votersData.filter(v => {
        return String(v.id).includes(filter) ||
               v.name.toLowerCase().includes(filter) ||
               v.region.toLowerCase().includes(filter) ||
               (v.aadhaar && v.aadhaar.includes(filter));
    });
    
    if (filtered.length === 0) {
        tbody.innerHTML = `
            <tr>
                <td colspan="7" class="align-center text-muted">No voter records match the criteria.</td>
            </tr>
        `;
        return;
    }
    
    tbody.innerHTML = filtered.map(v => `
        <tr>
            <td><strong>${v.id}</strong></td>
            <td>${v.name}</td>
            <td>${v.region}</td>
            <td>${v.aadhaar || 'N/A'}</td>
            <td>
                <span class="status-badge ${v.hasVoted ? 'badge-voted' : 'badge-notvoted'}">
                    ${v.hasVoted ? 'VOTED' : 'NOT VOTED'}
                </span>
            </td>
            <td>${v.votedCandidate || 'None'}</td>
            <td>
                <button class="btn btn-danger btn-sm" onclick="triggerDirectVoterDelete(${v.id})">🗑️ Delete</button>
            </td>
        </tr>
    `).join('');
}

async function triggerDirectVoterDelete(id) {
    if (!confirm(`Are you sure you want to de-register voter ID ${id}?`)) return;
    try {
        const res = await fetch(`${API}/voters?id=${id}`, { method: 'DELETE' });
        if (res.ok) {
            refreshAllData();
        }
    } catch(e) {
        console.error('Direct voter delete error:', e);
    }
}

/* ─────────────────────────────────────────────────────────────────────────────
   CANDIDATES AVL HEIGHTS
   ───────────────────────────────────────────────────────────────────────────── */
async function fetchHeights() {
    try {
        const res = await fetch(`${API}/benchmark/height`).then(r => r.json());
        const bstH = res.bstHeight || 0;
        const avlH = res.avlHeight || 0;
        
        setText('h-bst-val', bstH);
        setText('h-avl-val', avlH);
        
        const bstBar = $('h-bst-bar');
        const avlBar = $('h-avl-bar');
        
        if (bstBar) bstBar.style.height = `${Math.min(bstH * 5, 100)}%`;
        if (avlBar) avlBar.style.height = `${Math.min(avlH * 5, 100)}%`;
    } catch(err) {
        console.error('Error fetching heights:', err);
    }
}

/* ─────────────────────────────────────────────────────────────────────────────
   INDEXING LAB (B-Tree, B+ Tree, Segment/Fenwick)
   ───────────────────────────────────────────────────────────────────────────── */
async function fetchBTree() {
    const container = $('btree-visualizer');
    if (!container) return;
    container.innerHTML = 'Loading B-Tree indexes...';
    
    try {
        const res = await fetch(`${API}/indexing/btree`).then(r => r.json());
        
        if (!res.tree || res.tree === 'null') {
            container.innerHTML = '<span class="text-muted">B-Tree is currently empty. Register voter records to build indexes.</span>';
            return;
        }
        
        container.innerHTML = '';
        
        const levels = {};
        function traverseBTree(node, depth) {
            if (!node || node === 'null') return;
            if (!levels[depth]) levels[depth] = [];
            levels[depth].push(node);
            
            if (!node.leaf && node.children) {
                node.children.forEach(child => {
                    if (child) traverseBTree(child, depth + 1);
                });
            }
        }
        
        traverseBTree(res.tree, 0);
        
        Object.keys(levels).forEach(depth => {
            const row = document.createElement('div');
            row.className = 'btree-level';
            
            levels[depth].forEach(node => {
                const nodeDiv = document.createElement('div');
                nodeDiv.className = `btree-node ${node.leaf ? 'btree-leaf-indicator' : ''}`;
                
                const keysHtml = (node.keys || []).map(key => `
                    <div class="btree-key">${key}</div>
                `).join('');
                
                nodeDiv.innerHTML = keysHtml;
                row.appendChild(nodeDiv);
            });
            container.appendChild(row);
        });
    } catch(err) {
        container.innerHTML = '<span class="text-red">Failed to fetch B-Tree structures.</span>';
    }
}

// B+ Tree Range search trigger
const btnBplus = $('btn-bplus-query');
if (btnBplus) {
    btnBplus.addEventListener('click', async () => {
        const min = parseInt($('bplus-min-id').value) || 0;
        const max = parseInt($('bplus-max-id').value) || 999999;
        const list = $('bplus-results-list');
        if (!list) return;
        
        list.innerHTML = 'Executing B+ Tree range scans...';
        
        try {
            const res = await fetch(`${API}/indexing/bplus?min=${min}&max=${max}`).then(r => r.json());
            const results = res.results || [];
            
            if (results.length === 0) {
                list.innerHTML = '<span class="text-muted">No records found in this range.</span>';
                return;
            }
            
            list.innerHTML = results.map(item => `
                <div class="range-item">📍 ID ${item}</div>
            `).join('');
        } catch(err) {
            list.innerHTML = '<span class="text-red">Error querying range index.</span>';
        }
    });
}

// Segment Tree and Fenwick Tree Operations
let regionalVotes = [250, 480, 150, 320, 600, 290];

function renderRegionsArray() {
    const view = $('regions-array-view');
    if (!view) return;
    
    const regions = ['North', 'East', 'West', 'South', 'Central', 'Northeast'];
    view.innerHTML = regionalVotes.map((votes, idx) => `
        <div class="array-cell" id="array-cell-${idx}">
            <span class="cell-index">Region ${idx}</span>
            <span class="cell-val">${votes}</span>
            <span class="cell-label">${regions[idx]}</span>
        </div>
    `).join('');
}

function triggerCellAnimation(startIdx, endIdx) {
    for (let i = startIdx; i <= endIdx; i++) {
        const cell = $(`array-cell-${i}`);
        if (cell) {
            cell.classList.remove('updated');
            void cell.offsetWidth;
            cell.classList.add('updated');
        }
    }
}

// Segment Tree query/update triggers
const btnSegQuery = $('btn-seg-query');
if (btnSegQuery) {
    btnSegQuery.addEventListener('click', async () => {
        const l = parseInt($('seg-query-l').value) || 0;
        const r = parseInt($('seg-query-r').value) || 0;
        const box = $('seg-lab-result');
        if (l > r) {
            box.textContent = 'Result: Error (Start > End)';
            return;
        }
        try {
            const res = await fetch(`${API}/indexing/segment?l=${l}&r=${r}`).then(r => r.json());
            box.textContent = `Result: Total votes between Region ${l} and Region ${r} = ${res.sum}`;
            triggerCellAnimation(l, r);
        } catch(err) {
            box.textContent = 'Result: Network error';
        }
    });
}

const btnSegUpdate = $('btn-seg-update');
if (btnSegUpdate) {
    btnSegUpdate.addEventListener('click', async () => {
        const l = parseInt($('seg-query-l').value) || 0;
        const r = parseInt($('seg-query-r').value) || 0;
        const val = parseInt($('seg-update-val').value) || 0;
        const box = $('seg-lab-result');
        if (l > r) {
            box.textContent = 'Result: Error (Start > End)';
            return;
        }
        try {
            const res = await fetch(`${API}/indexing/segment`, {
                method: 'POST',
                headers: { 'Content-Type': 'application/json' },
                body: JSON.stringify({ l, r, val })
            }).then(r => r.json());
            
            if (res.success) {
                for (let i = l; i <= r; i++) regionalVotes[i] += val;
                renderRegionsArray();
                box.textContent = `Result: Successfully added ${val} votes to Regions ${l}➔${r}.`;
                triggerCellAnimation(l, r);
            }
        } catch(err) {
            box.textContent = 'Result: Update failed';
        }
    });
}

// Fenwick Tree prefix sum triggers
const btnFenQuery = $('btn-fen-query');
if (btnFenQuery) {
    btnFenQuery.addEventListener('click', async () => {
        const idx = parseInt($('fen-query-idx').value) || 1;
        const box = $('fen-lab-result');
        try {
            const res = await fetch(`${API}/indexing/fenwick?idx=${idx}`).then(r => r.json());
            box.textContent = `Result: Cumulative prefix sum from Region 1 up to ${idx} = ${res.prefixSum} votes`;
            triggerCellAnimation(0, idx - 1);
        } catch(err) {
            box.textContent = 'Result: Network error';
        }
    });
}

const btnFenUpdate = $('btn-fen-update');
if (btnFenUpdate) {
    btnFenUpdate.addEventListener('click', async () => {
        const idx = parseInt($('fen-update-idx').value) || 1;
        const delta = parseInt($('fen-update-val').value) || 0;
        const box = $('fen-lab-result');
        try {
            const res = await fetch(`${API}/indexing/fenwick`, {
                method: 'POST',
                headers: { 'Content-Type': 'application/json' },
                body: JSON.stringify({ idx, delta })
            }).then(r => r.json());
            
            if (res.success) {
                regionalVotes[idx - 1] += delta;
                renderRegionsArray();
                box.textContent = `Result: Successfully added delta ${delta} to Region ${idx} in Fenwick Tree.`;
                triggerCellAnimation(idx - 1, idx - 1);
            }
        } catch(err) {
            box.textContent = 'Result: Update failed';
        }
    });
}

// Tree layouts comparison check
const btnCheckIsomorphism = $('btn-check-tree-isomorphism');
if (btnCheckIsomorphism) {
    btnCheckIsomorphism.addEventListener('click', async () => {
        const box = $('tree-comp-result');
        box.textContent = 'Running structural isomorphism audits...';
        try {
            const res = await fetch(`${API}/indexing/compare`).then(r => r.json());
            box.innerHTML = `
                Symmetry Audit Results: <br>
                • Are layouts isomorphic (mirror structural symmetry)? <strong class="${res.isomorphic ? 'text-green' : 'text-red'}">${res.isomorphic ? 'YES' : 'NO'}</strong> <br>
                • Are layouts identical (same keys & values)? <strong class="${res.identical ? 'text-green' : 'text-red'}">${res.identical ? 'YES' : 'NO'}</strong>
            `;
        } catch(err) {
            box.textContent = 'Audit query failed.';
        }
    });
}

/* ─────────────────────────────────────────────────────────────────────────────
   ELECTION NETWORK TOPOLOGY & GRAPH ROUTERS
   ───────────────────────────────────────────────────────────────────────────── */
async function fetchNetworkData() {
    try {
        const [net, mst, paths, sccs] = await Promise.all([
            fetch(`${API}/network?src=${activeNetworkSource}`).then(r => r.json()),
            fetch(`${API}/network/mst`).then(r => r.json()),
            fetch(`${API}/network/paths?src=${activeNetworkSource}`).then(r => r.json()),
            fetch(`${API}/network/sccs`).then(r => r.json())
        ]);
        networkGraphData = net;
        networkMSTData = mst;
        networkPathsData = paths;
        networkSccData = sccs;
        
        updateNetworkUI();
    } catch(e) {
        console.error('Error fetching network data:', e);
    }
}

function updateNetworkUI() {
    if (!networkGraphData || !networkMSTData || !networkPathsData || !networkSccData) return;

    setText('net-active-badge', activeNetworkSource);
    setText('net-components', String(networkGraphData.components || 1));
    setText('net-cycle', networkGraphData.cycle ? 'Yes' : 'No');
    setText('net-bfs', (networkGraphData.bfs || []).map(getShortName).join(' ➔ '));

    const sccText = (networkSccData.sccs || []).map(comp => 
        '[' + comp.map(getShortName).join(', ') + ']'
    ).join(' | ');
    setText('net-sccs', sccText || 'None');

    const nodes = networkGraphData.graph.nodes || [];
    nodes.forEach(node => {
        if (!NODE_POSITIONS[node]) {
            NODE_POSITIONS[node] = { x: 320 + Math.random() * 60, y: 150 + Math.random() * 50 };
        }
    });

    populateDropdowns(nodes);

    const pathsBox = $('net-paths-list');
    if (pathsBox) {
        pathsBox.innerHTML = '';
        const dists = networkPathsData.dijkstra || {};

        const sortedNodes = [...nodes].sort((a, b) => {
            const da = dists[a] === null || dists[a] === undefined ? 999999 : dists[a];
            const db = dists[b] === null || dists[b] === undefined ? 999999 : dists[b];
            return da - db;
        });

        sortedNodes.forEach(node => {
            const d = dists[node];
            const isActive = node === activeNetworkSource;
            const isUnreachable = d === null || d === undefined || d === 1000000;
            
            let costText = `${d} km`;
            let costCls = '';
            if (isActive) {
                costText = 'Source';
                costCls = 'active';
            } else if (isUnreachable) {
                costText = 'Offline';
                costCls = 'unreachable';
            }

            const div = document.createElement('div');
            div.className = 'path-item';
            div.innerHTML = `
                <span class="path-node">
                    <span class="path-node-icon">${isActive ? '🏁' : '📍'}</span>
                    ${node.replace('_', ' ')}
                </span>
                <span class="path-cost ${costCls}">${costText}</span>
            `;
            pathsBox.appendChild(div);
        });
    }

    const bfBox = $('bellman-ford-results');
    if (bfBox) {
        const bfDists = networkPathsData.bellmanFord || {};
        const negativeCycle = networkPathsData.bellmanFordNegativeCycle;
        
        let bfHtml = '';
        if (negativeCycle) {
            bfHtml = '<span class="text-red font-semibold">⚠️ WARNING: Infinite loop discount cycle detected (Negative Cycle)! Shortest paths are unbounded.</span>';
        } else {
            bfHtml = '<strong>Bellman-Ford Shortest paths from HQ:</strong><br>';
            Object.keys(bfDists).forEach(key => {
                const distVal = bfDists[key];
                const displayDist = (distVal === null || distVal === 1000000) ? 'Offline' : `${distVal} km`;
                bfHtml += `• ${key}: <strong class="text-green">${displayDist}</strong><br>`;
            });
        }
        bfBox.innerHTML = bfHtml;
    }

    const fwMatrix = $('fw-matrix');
    if (fwMatrix) {
        const matrix = networkPathsData.floydWarshall || [];
        const mNodes = networkPathsData.nodes || [];
        
        let fwHtml = '<thead><tr><th></th>';
        mNodes.forEach(node => {
            fwHtml += `<th>${getShortName(node)}</th>`;
        });
        fwHtml += '</tr></thead><tbody>';
        
        for (let i = 0; i < matrix.length; i++) {
            fwHtml += `<tr><th><strong>${getShortName(mNodes[i])}</strong></th>`;
            for (let j = 0; j < matrix[i].length; j++) {
                const cellVal = matrix[i][j];
                const displayCell = cellVal === null || cellVal === 1000000 ? '∞' : cellVal;
                fwHtml += `<td>${displayCell}</td>`;
            }
            fwHtml += '</tr>';
        }
        fwHtml += '</tbody>';
        fwMatrix.innerHTML = fwHtml;
    }

    const timeline = $('task-timeline');
    if (timeline) {
        timeline.innerHTML = '';
        const order = networkPathsData.topologicalOrder || [0, 1, 2, 3, 4, 5, 6];
        const taskNames = ['Prep', 'Setup', 'Calibrate', 'Test', 'Deploy', 'Audit', 'Report'];
        
        order.forEach((taskNum, idx) => {
            const node = document.createElement('div');
            node.className = `t-task-node ${idx === 0 ? 'active-task' : ''}`;
            node.innerHTML = `
                <span class="t-task-num">Step ${idx + 1}</span>
                <span class="t-task-name">${taskNames[taskNum] || 'Task'}</span>
            `;
            timeline.appendChild(node);
            
            if (idx < order.length - 1) {
                const arrow = document.createElement('div');
                arrow.className = 't-arrow';
                arrow.textContent = '➔';
                timeline.appendChild(arrow);
            }
        });
    }

    drawNetworkCanvas();
}

function populateDropdowns(nodes) {
    const srcSel = $('edge-src-select');
    const destSel = $('edge-dest-select');
    const delSel = $('delete-node-select');
    
    if (!srcSel || !destSel || !delSel) return;
    
    const prevSrc = srcSel.value;
    const prevDest = destSel.value;
    const prevDel = delSel.value;
    
    srcSel.innerHTML = '';
    destSel.innerHTML = '';
    delSel.innerHTML = '<option value="">-- Delete Hub --</option>';
    
    nodes.forEach(node => {
        const opt1 = document.createElement('option');
        opt1.value = node;
        opt1.textContent = getShortName(node);
        srcSel.appendChild(opt1);
        
        const opt2 = document.createElement('option');
        opt2.value = node;
        opt2.textContent = getShortName(node);
        destSel.appendChild(opt2);
        
        if (node !== 'HQ') {
            const opt3 = document.createElement('option');
            opt3.value = node;
            opt3.textContent = getShortName(node);
            delSel.appendChild(opt3);
        }
    });
    
    if (nodes.includes(prevSrc)) srcSel.value = prevSrc;
    if (nodes.includes(prevDest)) destSel.value = prevDest;
    if (nodes.includes(prevDel)) delSel.value = prevDel;
}

function getFlowEdges() {
    if (!networkGraphData || !networkPathsData) return [];
    const edges = networkGraphData.graph.edges || [];
    const dist = networkPathsData.dijkstra || {};
    const flowEdges = [];

    if (highlightMST) {
        if (!networkMSTData) return [];
        const mstEdges = networkMSTData.kruskal || [];
        const mstAdj = {};
        networkGraphData.graph.nodes.forEach(n => mstAdj[n] = []);
        mstEdges.forEach(e => {
            if (mstAdj[e.src] && mstAdj[e.dest]) {
                mstAdj[e.src].push({ dest: e.dest, weight: e.weight });
                mstAdj[e.dest].push({ dest: e.src, weight: e.weight });
            }
        });

        const visited = new Set();
        const queue = [activeNetworkSource];
        visited.add(activeNetworkSource);

        while (queue.length > 0) {
            const u = queue.shift();
            (mstAdj[u] || []).forEach(edge => {
                if (!visited.has(edge.dest)) {
                    visited.add(edge.dest);
                    flowEdges.push({ src: u, dest: edge.dest });
                    queue.push(edge.dest);
                }
            });
        }
    } else {
        edges.forEach(edge => {
            const u = edge.src;
            const v = edge.dest;
            const w = edge.weight;
            if (dist[u] !== undefined && dist[v] !== undefined && dist[u] !== null && dist[v] !== null) {
                if (dist[u] + w === dist[v]) {
                    flowEdges.push({ src: u, dest: v });
                } else if (dist[v] + w === dist[u]) {
                    flowEdges.push({ src: v, dest: u });
                }
            }
        });
    }
    return flowEdges;
}

/* ── Animation Engine for Flowing Signal Pulses ── */
let particles = [];
let animationFrameId = null;

function updateParticles(dt) {
    const flowEdges = getFlowEdges();
    const edgeKey = edge => `${edge.src}->${edge.dest}`;
    const flowKeys = new Set(flowEdges.map(edgeKey));
    
    particles = particles.filter(p => flowKeys.has(`${p.src}->${p.dest}`));
    
    flowEdges.forEach(edge => {
        const exists = particles.some(p => p.src === edge.src && p.dest === edge.dest);
        if (!exists) {
            particles.push({
                src: edge.src,
                dest: edge.dest,
                progress: Math.random(),
                speed: 0.35 + Math.random() * 0.1
            });
            particles.push({
                src: edge.src,
                dest: edge.dest,
                progress: (Math.random() + 0.5) % 1.0,
                speed: 0.35 + Math.random() * 0.1
            });
        }
    });
    
    particles.forEach(p => {
        p.progress += p.speed * dt;
        if (p.progress >= 1) {
            p.progress = 0;
        }
    });
}

function startAnimationLoop() {
    if (animationFrameId) cancelAnimationFrame(animationFrameId);
    let lastTime = performance.now();
    
    function loop(now) {
        const dt = Math.min((now - lastTime) / 1000, 0.1);
        lastTime = now;
        
        updateParticles(dt);
        drawNetworkCanvas();
        
        animationFrameId = requestAnimationFrame(loop);
    }
    animationFrameId = requestAnimationFrame(loop);
}

function drawNetworkCanvas() {
    const canvas = $('network-canvas');
    if (!canvas) return;
    const ctx = canvas.getContext('2d');

    const width = 700;
    const height = 350;
    
    const dpr = window.devicePixelRatio || 1;
    if (canvas.width !== width * dpr) {
        canvas.style.width = width + 'px';
        canvas.style.height = height + 'px';
        canvas.width = width * dpr;
        canvas.height = height * dpr;
    }
    
    ctx.save();
    ctx.clearRect(0, 0, width * dpr, height * dpr);
    ctx.scale(dpr, dpr);

    if (!networkGraphData || !networkMSTData || !networkPathsData) {
        ctx.fillStyle = '#7f849e';
        ctx.font = '14px "Inter", sans-serif';
        ctx.textAlign = 'center';
        ctx.textBaseline = 'middle';
        ctx.fillText('Loading Network Topology Map...', width/2, height/2);
        ctx.restore();
        return;
    }

    const nodes = networkGraphData.graph.nodes || [];
    if (nodes.length === 0) {
        ctx.fillStyle = '#4f5678';
        ctx.font = 'bold 13px "Inter", sans-serif';
        ctx.textAlign = 'center';
        ctx.textBaseline = 'middle';
        ctx.fillText('Network Empty', width / 2, height / 2 - 10);
        ctx.font = '11px "Inter", sans-serif';
        ctx.fillStyle = '#8c93b2';
        ctx.fillText('Use the editor panel to add hub nodes and connect them manually.', width / 2, height / 2 + 12);
        ctx.restore();
        return;
    }

    const edges = networkGraphData.graph.edges || [];
    const dist = networkPathsData.dijkstra || {};

    const isShortestPathEdge = (u, v, weight) => {
        if (highlightMST) return false;
        if (dist[u] === undefined || dist[v] === undefined || dist[u] === null || dist[v] === null) return false;
        return (dist[u] + weight === dist[v]) || (dist[v] + weight === dist[u]);
    };

    const isMstEdge = (u, v) => {
        if (!highlightMST || !networkMSTData) return false;
        return networkMSTData.kruskal.some(e => 
            (e.src === u && e.dest === v) || (e.src === v && e.dest === u)
        );
    };

    edges.forEach(edge => {
        const p1 = NODE_POSITIONS[edge.src];
        const p2 = NODE_POSITIONS[edge.dest];
        if (!p1 || !p2) return;

        const mst = isMstEdge(edge.src, edge.dest);
        const sp = isShortestPathEdge(edge.src, edge.dest, edge.weight);

        ctx.beginPath();
        ctx.moveTo(p1.x, p1.y);
        ctx.lineTo(p2.x, p2.y);

        if (mst) {
            ctx.strokeStyle = '#3cc394';
            ctx.lineWidth = 4.5;
            ctx.shadowColor = 'rgba(60, 195, 148, 0.4)';
            ctx.shadowBlur = 8;
        } else if (sp) {
            ctx.strokeStyle = '#4d84f0';
            ctx.lineWidth = 4.5;
            ctx.shadowColor = 'rgba(77, 132, 240, 0.4)';
            ctx.shadowBlur = 8;
        } else {
            ctx.strokeStyle = 'rgba(79, 86, 120, 0.35)';
            ctx.lineWidth = 2;
            ctx.shadowBlur = 0;
        }

        ctx.stroke();
        ctx.shadowBlur = 0;
    });

    particles.forEach(p => {
        const p1 = NODE_POSITIONS[p.src];
        const p2 = NODE_POSITIONS[p.dest];
        if (!p1 || !p2) return;
        
        const px = p1.x + (p2.x - p1.x) * p.progress;
        const py = p1.y + (p2.y - p1.y) * p.progress;
        
        ctx.beginPath();
        ctx.arc(px, py, 4, 0, Math.PI * 2);
        ctx.fillStyle = highlightMST ? '#3cc394' : '#4d84f0';
        ctx.shadowColor = highlightMST ? '#3cc394' : '#4d84f0';
        ctx.shadowBlur = 10;
        ctx.fill();
        
        ctx.beginPath();
        ctx.arc(px, py, 8, 0, Math.PI * 2);
        ctx.fillStyle = highlightMST ? 'rgba(60, 195, 148, 0.2)' : 'rgba(77, 132, 240, 0.2)';
        ctx.fill();
        
        ctx.shadowBlur = 0;
    });

    edges.forEach(edge => {
        const p1 = NODE_POSITIONS[edge.src];
        const p2 = NODE_POSITIONS[edge.dest];
        if (!p1 || !p2) return;

        const mx = (p1.x + p2.x) / 2;
        const my = (p1.y + p2.y) / 2;
        const label = `${edge.weight} km`;

        ctx.font = 'bold 9px "Inter", sans-serif';
        const tw = ctx.measureText(label).width;

        ctx.fillStyle = '#090b10';
        ctx.strokeStyle = 'rgba(79, 86, 120, 0.5)';
        ctx.lineWidth = 1;
        
        ctx.beginPath();
        const rx = mx - tw/2 - 5;
        const ry = my - 8;
        const rw = tw + 10;
        const rh = 16;
        const radius = 4;
        
        ctx.roundRect ? ctx.roundRect(rx, ry, rw, rh, radius) : ctx.rect(rx, ry, rw, rh);
        ctx.fill();
        ctx.stroke();

        ctx.fillStyle = '#e5e9f4';
        ctx.textAlign = 'center';
        ctx.textBaseline = 'middle';
        ctx.fillText(label, mx, my);
    });

    nodes.forEach(nodeName => {
        const p = NODE_POSITIONS[nodeName];
        if (!p) return;

        const isActive = nodeName === activeNetworkSource;
        const isHovered = nodeName === hoveredNode;
        const radius = 28;

        if (isActive) {
            ctx.shadowColor = '#4d84f0';
            ctx.shadowBlur = 14;
        } else if (isHovered) {
            ctx.shadowColor = '#e2a93b';
            ctx.shadowBlur = 10;
        } else {
            ctx.shadowBlur = 0;
        }

        const grad = ctx.createRadialGradient(p.x, p.y, 4, p.x, p.y, radius);
        if (isActive) {
            grad.addColorStop(0, '#1d233c');
            grad.addColorStop(1, '#0e111a');
        } else if (isHovered) {
            grad.addColorStop(0, '#2b2316');
            grad.addColorStop(1, '#0f1118');
        } else {
            grad.addColorStop(0, '#151926');
            grad.addColorStop(1, '#0c0e14');
        }

        ctx.fillStyle = grad;
        ctx.beginPath();
        ctx.arc(p.x, p.y, radius, 0, Math.PI * 2);
        ctx.fill();

        if (isActive) {
            ctx.strokeStyle = '#4d84f0';
            ctx.lineWidth = 2.5;
        } else if (isHovered) {
            ctx.strokeStyle = '#e2a93b';
            ctx.lineWidth = 2;
        } else {
            ctx.strokeStyle = '#252b3e';
            ctx.lineWidth = 1.5;
        }
        ctx.stroke();
        ctx.shadowBlur = 0;

        if (isActive) {
            ctx.fillStyle = '#4d84f0';
            ctx.beginPath();
            ctx.arc(p.x, p.y, 4, 0, Math.PI * 2);
            ctx.fill();
        }

        ctx.font = 'bold 11px "Inter", sans-serif';
        ctx.fillStyle = isActive ? '#ffffff' : (isHovered ? '#e2a93b' : '#8c93b2');
        ctx.textAlign = 'center';
        ctx.textBaseline = 'middle';
        
        const shortName = getShortName(nodeName);
        if (isActive) {
            ctx.fillText(shortName, p.x, p.y - 10);
        } else {
            ctx.fillText(shortName, p.x, p.y);
        }
    });

    ctx.restore();
}

function initNetworkInteractivity() {
    const canvas = $('network-canvas');
    if (!canvas) return;

    canvas.addEventListener('mousedown', e => {
        const rect = canvas.getBoundingClientRect();
        const scaleX = 700 / rect.width;
        const scaleY = 350 / rect.height;
        const mx = (e.clientX - rect.left) * scaleX;
        const my = (e.clientY - rect.top) * scaleY;

        for (const [name, pos] of Object.entries(NODE_POSITIONS)) {
            const dist = Math.hypot(mx - pos.x, my - pos.y);
            if (dist <= 28) {
                draggedNode = name;
                dragStartPos = { x: mx, y: my };
                isDragging = false;
                break;
            }
        }
    });

    canvas.addEventListener('mousemove', e => {
        const rect = canvas.getBoundingClientRect();
        const scaleX = 700 / rect.width;
        const scaleY = 350 / rect.height;
        const mx = (e.clientX - rect.left) * scaleX;
        const my = (e.clientY - rect.top) * scaleY;

        if (draggedNode) {
            if (dragStartPos && Math.hypot(mx - dragStartPos.x, my - dragStartPos.y) > 4) {
                isDragging = true;
            }
            NODE_POSITIONS[draggedNode].x = Math.max(30, Math.min(670, mx));
            NODE_POSITIONS[draggedNode].y = Math.max(30, Math.min(320, my));
            return;
        }

        let found = null;
        for (const [name, pos] of Object.entries(NODE_POSITIONS)) {
            const dist = Math.hypot(mx - pos.x, my - pos.y);
            if (dist <= 28) {
                found = name;
                break;
            }
        }

        if (hoveredNode !== found) {
            hoveredNode = found;
            canvas.style.cursor = hoveredNode ? 'pointer' : 'default';
        }
    });

    canvas.addEventListener('mouseup', () => {
        if (draggedNode && !isDragging) {
            activeNetworkSource = draggedNode;
            fetchNetworkData();
        }
        draggedNode = null;
        dragStartPos = null;
        isDragging = false;
    });

    const mstToggle = $('toggle-mst');
    if (mstToggle) {
        mstToggle.addEventListener('change', e => {
            highlightMST = e.target.checked;
            drawNetworkCanvas();
        });
    }

    const btnAddNode = $('btn-add-node');
    if (btnAddNode) {
        btnAddNode.addEventListener('click', async () => {
            const input = $('node-name-input');
            const name = input.value.trim().replace(/\s+/g, '_');
            if (!name) return;
            
            try {
                const res = await fetch(`${API}/network/node`, {
                    method: 'POST',
                    headers: { 'Content-Type': 'application/json' },
                    body: JSON.stringify({ name })
                });
                if (res.ok) {
                    input.value = '';
                    fetchNetworkData();
                }
            } catch(e) { console.error('Add node error:', e); }
        });
    }

    const btnAddEdge = $('btn-add-edge');
    if (btnAddEdge) {
        btnAddEdge.addEventListener('click', async () => {
            const src = $('edge-src-select').value;
            const dest = $('edge-dest-select').value;
            const weight = parseInt($('edge-weight-input').value) || 10;
            
            if (!src || !dest || src === dest) return;
            
            try {
                const res = await fetch(`${API}/network/edge`, {
                    method: 'POST',
                    headers: { 'Content-Type': 'application/json' },
                    body: JSON.stringify({ src, dest, weight })
                });
                if (res.ok) {
                    $('edge-weight-input').value = '';
                    fetchNetworkData();
                }
            } catch(e) { console.error('Add edge error:', e); }
        });
    }

    const btnDelNode = $('btn-delete-node');
    if (btnDelNode) {
        btnDelNode.addEventListener('click', async () => {
            const name = $('delete-node-select').value;
            if (!name) return;
            
            try {
                const res = await fetch(`${API}/network/node?name=${name}`, { method: 'DELETE' });
                if (res.ok) {
                    if (activeNetworkSource === name) activeNetworkSource = 'HQ';
                    fetchNetworkData();
                }
            } catch(e) { console.error('Delete node error:', e); }
        });
    }

    const btnResetGraph = $('btn-reset-graph');
    if (btnResetGraph) {
        btnResetGraph.addEventListener('click', async () => {
            if (!confirm('Are you sure you want to reset the topology map & restore default SQL sample data?')) return;
            try {
                const res = await fetch(`${API}/network/reset`, { method: 'POST' });
                if (res.ok) {
                    activeNetworkSource = 'HQ';
                    
                    NODE_POSITIONS['HQ'] = { x: 90,  y: 175 };
                    NODE_POSITIONS['North_Hub'] = { x: 250, y: 75  };
                    NODE_POSITIONS['South_Hub'] = { x: 250, y: 275 };
                    NODE_POSITIONS['Station_1'] = { x: 450, y: 75  };
                    NODE_POSITIONS['Station_2'] = { x: 450, y: 275 };
                    NODE_POSITIONS['Station_3'] = { x: 610, y: 175 };
                    
                    Object.keys(NODE_POSITIONS).forEach(k => {
                        if (!['HQ','North_Hub','South_Hub','Station_1','Station_2','Station_3'].includes(k)) {
                            delete NODE_POSITIONS[k];
                        }
                    });

                    refreshAllData();
                }
            } catch(e) { console.error('Reset graph error:', e); }
        });
    }

    const btnClearGraph = $('btn-clear-graph');
    if (btnClearGraph) {
        btnClearGraph.addEventListener('click', async () => {
            if (!confirm('Are you sure you want to remove ALL hubs from the network map?')) return;
            try {
                const res = await fetch(`${API}/network/clear`, { method: 'POST' });
                if (res.ok) {
                    activeNetworkSource = 'HQ';
                    fetchNetworkData();
                }
            } catch(e) { console.error('Clear graph error:', e); }
        });
    }
}

/* ─────────────────────────────────────────────────────────────────────────────
   PERFORMANCE SPEED BENCHMARKS VISUALIZER
   ───────────────────────────────────────────────────────────────────────────── */
const btnRunBenchmarks = $('btn-run-benchmarks');
if (btnRunBenchmarks) {
    btnRunBenchmarks.addEventListener('click', async () => {
        const status = $('benchmark-status');
        status.className = 'benchmark-status-running';
        status.textContent = '⚡ Server running Bubble, Merge, Quick, Heap, and Radix Sort benchmarks...';
        
        try {
            const res = await fetch(`${API}/benchmark/sort`).then(r => r.json());
            sortingBenchmarkData = res;
            
            status.className = 'benchmark-status-idle';
            status.textContent = '✅ Benchmark computations completed successfully.';
            
            renderSortingCharts();
            renderSortingTable();
        } catch(err) {
            status.className = 'benchmark-status-idle';
            status.textContent = '❌ Benchmarking failed to execute.';
        }
    });
}

const sizeSelect = $('benchmark-size-select');
const typeSelect = $('benchmark-type-select');

if (sizeSelect && typeSelect) {
    sizeSelect.addEventListener('change', renderSortingCharts);
    typeSelect.addEventListener('change', renderSortingCharts);
}

function renderSortingCharts() {
    const container = $('benchmark-chart-bars');
    if (!container) return;
    
    if (!sortingBenchmarkData) {
        container.innerHTML = '<div class="chart-placeholder">Run speed tests to render comparison graphs...</div>';
        return;
    }
    
    const size = parseInt(sizeSelect.value);
    const type = typeSelect.value;
    
    const record = sortingBenchmarkData.find(r => r.size === size && r.type === type);
    if (!record) {
        container.innerHTML = '<div class="chart-placeholder">No records matching profile found.</div>';
        return;
    }
    
    container.innerHTML = '';
    
    const algorithms = [
        { key: 'bubble', label: 'Bubble Sort', fillCls: 'fill-bubble' },
        { key: 'merge',  label: 'Merge Sort',  fillCls: 'fill-merge' },
        { key: 'quick',  label: 'Quick Sort',  fillCls: 'fill-quick' },
        { key: 'heap',   label: 'Heap Sort',   fillCls: 'fill-heap' },
        { key: 'radix',  label: 'Radix Sort',  fillCls: 'fill-radix' }
    ];
    
    const validTimes = algorithms.map(alg => record[alg.key]).filter(t => t !== -1 && t !== null);
    const maxTime = Math.max(...validTimes, 0.001);
    
    algorithms.forEach(alg => {
        const tVal = record[alg.key];
        const displayVal = tVal === -1 || tVal === null ? 'N/A' : `${tVal.toFixed(3)} ms`;
        const percentage = tVal === -1 || tVal === null ? 0 : (tVal / maxTime) * 100;
        
        const row = document.createElement('div');
        row.className = 'chart-row';
        row.innerHTML = `
            <div class="chart-row-labels">
                <span class="chart-alg-name">${alg.label}</span>
                <span class="chart-alg-time">${displayVal}</span>
            </div>
            <div class="chart-bar-track">
                <div class="chart-bar-fill ${alg.fillCls}" id="bar-fill-alg-${alg.key}" style="width:0%"></div>
            </div>
        `;
        container.appendChild(row);
        
        requestAnimationFrame(() => setTimeout(() => {
            const bar = $(`bar-fill-alg-${alg.key}`);
            if (bar) bar.style.width = `${percentage}%`;
        }, 80));
    });
}

function renderSortingTable() {
    const tbody = $('benchmark-table-body');
    if (!tbody || !sortingBenchmarkData) return;
    
    tbody.innerHTML = sortingBenchmarkData.map(r => `
        <tr>
            <td><strong>${r.size} (${r.type})</strong></td>
            <td>${r.bubble === -1 || r.bubble === null ? 'N/A' : r.bubble.toFixed(3) + ' ms'}</td>
            <td>${r.merge.toFixed(3)} ms</td>
            <td>${r.quick.toFixed(3)} ms</td>
            <td>${r.heap.toFixed(3)} ms</td>
            <td>${r.radix.toFixed(3)} ms</td>
        </tr>
    `).join('');
}

/* ─────────────────────────────────────────────────────────────────────────────
   CAMPAIGN RESOURCE & DECISION MATRIX OPTIMIZERS
   ───────────────────────────────────────────────────────────────────────────── */
const btnHuffman = $('btn-huffman-compress');
if (btnHuffman) {
    btnHuffman.addEventListener('click', async () => {
        const text = $('huffman-text-input').value;
        if (!text) return;
        
        try {
            const res = await fetch(`${API}/optimize/huffman`, {
                method: 'POST',
                headers: { 'Content-Type': 'application/json' },
                body: JSON.stringify({ text })
            });
            const data = await res.json();
            
            if (res.ok) {
                setText('huff-orig-bits', data.originalBits);
                setText('huff-comp-bits', data.compressedBits);
                
                const ratio = ((1 - (data.compressedBits / data.originalBits)) * 100).toFixed(1);
                setText('huff-ratio', `${ratio}% Saved`);
                
                let codesHtml = '';
                Object.keys(data.codes).forEach(char => {
                    const displayChar = char === ' ' ? 'Space' : char;
                    codesHtml += `[${displayChar}: ${data.codes[char]}] `;
                });
                setHtml('huffman-codes-map', codesHtml);
                setText('huffman-encoded-stream', data.encoded);
            }
        } catch(err) {
            console.error('Huffman compression failed:', err);
        }
    });
}

const btnCoinChange = $('btn-optimize-coins');
if (btnCoinChange) {
    btnCoinChange.addEventListener('click', async () => {
        const amount = parseInt($('coin-amount').value) || 6;
        try {
            const res = await fetch(`${API}/optimize/dp?s1=A&s2=B&amount=${amount}`).then(r => r.json());
            
            const gr = res.greedyCoinChange;
            const grBox = $('coin-greedy-res');
            if (gr === null) {
                grBox.innerHTML = '<span class="text-red">❌ FAILED — Exact change impossible</span>';
            } else {
                grBox.innerHTML = `💵 Coins: ${gr.join(', ')} <br><span class="text-muted" style="font-size:10px;margin-top:4px;display:block;">Total Coin count: ${gr.length}</span>`;
            }
            
            const dp = res.dpCoinChange;
            const dpBox = $('coin-dp-res');
            if (dp === null || dp.length === 0) {
                dpBox.innerHTML = '<span class="text-red">❌ FAILED</span>';
            } else {
                dpBox.innerHTML = `💎 Coins: ${dp.join(', ')} <br><span class="text-green" style="font-size:10px;margin-top:4px;display:block;">Total Coin count: ${dp.length} (optimal)</span>`;
            }
        } catch(err) {
            console.error('Coin change calculation error:', err);
        }
    });
}

async function runActivitySelection() {
    const box = $('activities-timeline-box');
    if (!box) return;
    box.innerHTML = 'Loading timeline...';
    
    try {
        const res = await fetch(`${API}/optimize/activity`).then(r => r.json());
        const list = res.activities || [];
        
        box.innerHTML = list.map((act, idx) => `
            <div class="act-item">
                <span class="act-badge">Session ${idx + 1}</span>
                <span class="act-name">${act.name}</span>
                <span class="act-hours">⌛ Hours: ${act.start}:00 ➔ ${act.end}:00</span>
            </div>
        `).join('');
    } catch(err) {
        box.innerHTML = '<span class="text-red">Failed to load activity selections.</span>';
    }
}

const btnKnapsack = $('btn-calc-knapsack');
if (btnKnapsack) {
    btnKnapsack.addEventListener('click', runKnapsacks);
}

async function runKnapsacks() {
    const cap = parseFloat($('knapsack-capacity').value) || 50;
    const fracBox = $('fractional-knapsack-res');
    const zeroBox = $('zeroone-knapsack-res');
    
    if (!fracBox || !zeroBox) return;
    
    fracBox.innerHTML = 'Allocating budget...';
    zeroBox.innerHTML = 'Evaluating optimal equipment sets...';
    
    try {
        const res = await fetch(`${API}/optimize/knapsack?cap=${cap}`).then(r => r.json());
        
        const alloc = res.fractionalAllocation || [];
        let fracHtml = `<strong>Maximum budget reach value: $${res.fractionalValue.toFixed(2)} ROI</strong><br>`;
        alloc.forEach(line => {
            fracHtml += `<div class="alloc-line">${line}</div>`;
        });
        fracBox.innerHTML = fracHtml;
        
        zeroBox.innerHTML = `
            <strong>Maximum equipment utility value: ${res.zeroOneValue} points</strong><br>
            <div class="alloc-line">Optimal set selected within budget limits ($${cap})</div>
            <div class="alloc-line" style="color:var(--muted); font-size:10px;">Solves the recurrence relation matrix: dp[i][w] = max(dp[i-1][w], dp[i-1][w-wi] + vi)</div>
        `;
    } catch(err) {
        fracBox.innerHTML = '<span class="text-red">Failed.</span>';
        zeroBox.innerHTML = '<span class="text-red">Failed.</span>';
    }
}

const btnDpSuite = $('btn-calc-dp-suite');
if (btnDpSuite) {
    btnDpSuite.addEventListener('click', runDpStringCalculations);
}

async function runDpStringCalculations() {
    const s1 = $('dp-s1').value || 'ABCDE';
    const s2 = $('dp-s2').value || 'ACE';
    
    setText('dp-lcs-val', '...');
    setText('dp-edit-val', '...');
    setText('dp-lis-val', '...');
    setText('dp-mcm-val', '...');
    
    try {
        const res = await fetch(`${API}/optimize/dp?s1=${s1}&s2=${s2}&amount=6`).then(r => r.json());
        
        setText('dp-lcs-val', res.lcs);
        setText('dp-edit-val', res.editDistance);
        setText('dp-lis-val', res.lis);
        setText('dp-mcm-val', res.mcm);
    } catch(err) {
        console.error('DP suite error:', err);
    }
}

/* ─────────────────────────────────────────────────────────────────────────────
   FILE OPERATIONS & SECURE VOTER ID CARD GENERATION (NEW FEATURES)
   ───────────────────────────────────────────────────────────────────────────── */

function initFileOperations() {
    // ── 1. Document Scanner Drag & Drop / Upload ──
    const scannerDropzone = $('scanner-dropzone');
    const scannerInput = $('scanner-file-input');
    
    if (scannerDropzone && scannerInput) {
        scannerDropzone.addEventListener('click', () => scannerInput.click());
        
        scannerDropzone.addEventListener('dragover', e => {
            e.preventDefault();
            scannerDropzone.classList.add('dragover');
        });
        
        scannerDropzone.addEventListener('dragleave', () => {
            scannerDropzone.classList.remove('dragover');
        });
        
        scannerDropzone.addEventListener('drop', e => {
            e.preventDefault();
            scannerDropzone.classList.remove('dragover');
            if (e.dataTransfer.files.length > 0) {
                handleScannerFile(e.dataTransfer.files[0]);
            }
        });
        
        scannerInput.addEventListener('change', e => {
            if (e.target.files.length > 0) {
                handleScannerFile(e.target.files[0]);
            }
        });
    }

    // ── 2. Bulk Import Drag & Drop / Upload ──
    const importDropzone = $('bulk-import-dropzone');
    const importInput = $('bulk-import-input');
    
    if (importDropzone && importInput) {
        importDropzone.addEventListener('click', () => importInput.click());
        
        importDropzone.addEventListener('dragover', e => {
            e.preventDefault();
            importDropzone.classList.add('dragover');
        });
        
        importDropzone.addEventListener('dragleave', () => {
            importDropzone.classList.remove('dragover');
        });
        
        importDropzone.addEventListener('drop', e => {
            e.preventDefault();
            importDropzone.classList.remove('dragover');
            if (e.dataTransfer.files.length > 0) {
                handleImportFile(e.dataTransfer.files[0]);
            }
        });
        
        importInput.addEventListener('change', e => {
            if (e.target.files.length > 0) {
                handleImportFile(e.target.files[0]);
            }
        });
    }

    // ── 3. Download Templates Buttons ──
    const btnCsvTemplate = $('btn-download-csv-template');
    if (btnCsvTemplate) {
        btnCsvTemplate.addEventListener('click', () => {
            const content = "id,name,region,aadhaar\n10099,John Doe,North,123412341234\n10123,Jane Miller,East,987698769876\n";
            triggerDownloadBlob(content, 'voters_template.csv', 'text/csv');
        });
    }

    const btnJsonTemplate = $('btn-download-json-template');
    if (btnJsonTemplate) {
        btnJsonTemplate.addEventListener('click', () => {
            const templateObj = [
                { id: 10099, name: "John Doe", region: "North", aadhaar: "123412341234" },
                { id: 10123, name: "Jane Miller", region: "East", aadhaar: "987698769876" }
            ];
            triggerDownloadBlob(JSON.stringify(templateObj, null, 2), 'voters_template.json', 'application/json');
        });
    }

    // ── 4. Export Registry Backups Buttons ──
    const btnExportCsv = $('btn-export-csv');
    if (btnExportCsv) {
        btnExportCsv.addEventListener('click', () => {
            if (votersData.length === 0) {
                alert('No voter records to export.');
                return;
            }
            let content = "id,name,region,aadhaar,hasVoted,votedCandidate\n";
            votersData.forEach(v => {
                content += `${v.id},"${v.name.replace(/"/g, '""')}","${v.region}","${v.aadhaar || ''}",${v.hasVoted},"${v.votedCandidate || 'None'}"\n`;
            });
            triggerDownloadBlob(content, 'voters_export.csv', 'text/csv');
        });
    }

    const btnExportJson = $('btn-export-json');
    if (btnExportJson) {
        btnExportJson.addEventListener('click', () => {
            if (votersData.length === 0) {
                alert('No voter records to export.');
                return;
            }
            triggerDownloadBlob(JSON.stringify(votersData, null, 2), 'voters_export.json', 'application/json');
        });
    }

    // ── 5. ID Card Action Buttons ──
    const btnCopySig = $('btn-copy-sig-hash');
    if (btnCopySig) {
        btnCopySig.addEventListener('click', () => {
            const hashText = $('vic-card-signature').textContent;
            navigator.clipboard.writeText(hashText).then(() => {
                const prevText = btnCopySig.textContent;
                btnCopySig.textContent = '✓ Copied!';
                setTimeout(() => { btnCopySig.textContent = prevText; }, 1500);
            });
        });
    }

    const btnPrintCard = $('btn-print-voter-card');
    if (btnPrintCard) {
        btnPrintCard.addEventListener('click', () => {
            window.print();
        });
    }
}

// ── Aadhaar OCR Scanner simulation parser ──
function handleScannerFile(file) {
    const laserBox = $('scanner-laser-box');
    const resultBadge = $('scanner-result-badge');
    
    if (!laserBox || !resultBadge) return;
    
    // Show scanning animation
    laserBox.classList.remove('hidden');
    resultBadge.classList.add('hidden');
    
    setTimeout(() => {
        // Hide laser scanning line
        laserBox.classList.add('hidden');
        resultBadge.classList.remove('hidden');
        
        // Mock OCR parsed data profiles
        const mockNames = ['Sophia Patel', 'Liam O\'Connor', 'David Miller', 'Elena Rostova', 'Yuki Tanaka', 'Kofi Mensah', 'Carlos Gomez'];
        const mockRegions = ['North', 'East', 'West', 'South', 'Central', 'Northeast'];
        
        const randomName = mockNames[Math.floor(Math.random() * mockNames.length)];
        const randomRegion = mockRegions[Math.floor(Math.random() * mockRegions.length)];
        
        // Generate random unique 5-digit ID that is not registered
        let randomId = 10000 + Math.floor(Math.random() * 89999);
        while (votersData.some(v => v.id === randomId)) {
            randomId = 10000 + Math.floor(Math.random() * 89999);
        }
        
        // Generate a random 12-digit Aadhaar number
        let randomAadhaar = '';
        for (let i = 0; i < 12; i++) {
            randomAadhaar += Math.floor(Math.random() * 10);
        }
        
        // Autofill registration form fields
        $('reg-voter-id').value = randomId;
        $('reg-voter-name').value = randomName;
        $('reg-voter-region').value = randomRegion;
        $('reg-voter-aadhaar').value = randomAadhaar;
        
        // Visual highlight focus on form submit button
        const btnReg = $('btn-register-voter');
        if (btnReg) {
            btnReg.classList.add('btn-success');
            setTimeout(() => btnReg.classList.remove('btn-success'), 1500);
        }
    }, 1800);
}

// ── Bulk File Import Parser ──
function handleImportFile(file) {
    const summaryPanel = $('import-summary-panel');
    if (!summaryPanel) return;
    
    summaryPanel.classList.remove('hidden');
    summaryPanel.innerHTML = '<span class="scanner-status">Reading file contents...</span>';
    
    const reader = new FileReader();
    
    reader.onload = async e => {
        const text = e.target.result;
        let records = [];
        
        try {
            if (file.name.endsWith('.json')) {
                // JSON parser
                const parsedObj = JSON.parse(text);
                records = Array.isArray(parsedObj) ? parsedObj : [parsedObj];
            } else {
                // Simple CSV parser
                const lines = text.split(/\r?\n/);
                const headers = lines[0].split(',').map(h => h.trim().toLowerCase());
                
                const idIdx = headers.indexOf('id');
                const nameIdx = headers.indexOf('name');
                const regionIdx = headers.indexOf('region');
                const aadhaarIdx = headers.indexOf('aadhaar');
                
                if (idIdx === -1 || nameIdx === -1 || regionIdx === -1 || aadhaarIdx === -1) {
                    summaryPanel.innerHTML = '<span class="text-red font-semibold">❌ Invalid CSV headers. Must contain: id, name, region, aadhaar.</span>';
                    return;
                }
                
                for (let i = 1; i < lines.length; i++) {
                    const line = lines[i].trim();
                    if (!line) continue;
                    
                    // Simple CSV split (not handling complex escaped comma quotes, but sufficient for standard templates)
                    const cols = line.split(',').map(c => c.replace(/^"|"$/g, '').trim());
                    if (cols.length < 4) continue;
                    
                    records.push({
                        id: parseInt(cols[idIdx]),
                        name: cols[nameIdx],
                        region: cols[regionIdx],
                        aadhaar: cols[aadhaarIdx]
                    });
                }
            }
            
            // Execute Sequential Bulk Registrations
            runBulkImports(records);
        } catch(err) {
            summaryPanel.innerHTML = '<span class="text-red font-semibold">❌ File parsing error. Ensure correct JSON or CSV format.</span>';
        }
    };
    
    reader.readAsText(file);
}

async function runBulkImports(records) {
    const panel = $('import-summary-panel');
    if (!panel) return;
    
    let total = records.length;
    let registered = 0;
    let duplicateIds = 0;
    let duplicateAadhaars = 0;
    let formatFailures = 0;
    let serverErrors = 0;
    
    panel.innerHTML = `<span class="scanner-status">Processing bulk ledger entries: 0 / ${total}...</span>`;
    
    for (let i = 0; i < total; i++) {
        const r = records[i];
        
        // Pre-validate locally to speed up and identify exact error categories
        const idVal = parseInt(r.id);
        const nameVal = r.name ? String(r.name).trim() : '';
        const regionVal = r.region ? String(r.region).trim() : 'North';
        const aadhaarVal = r.aadhaar ? String(r.aadhaar).trim() : '';
        
        if (isNaN(idVal) || !nameVal || !aadhaarVal) {
            formatFailures++;
            continue;
        }
        
        // Fraud Check 1: Duplicate Aadhaar format (12 digits)
        if (!aadhaarVal.match(/^\d{12}$/)) {
            formatFailures++;
            continue;
        }
        
        try {
            const res = await fetch(`${API}/voters`, {
                method: 'POST',
                headers: { 'Content-Type': 'application/json' },
                body: JSON.stringify({ id: idVal, name: nameVal, region: regionVal, aadhaar: aadhaarVal })
            });
            
            if (res.ok) {
                registered++;
            } else {
                const data = await res.json();
                const err = data.error || '';
                
                if (err.includes('Voter ID already registered')) {
                    duplicateIds++;
                } else if (err.includes('Aadhaar number already registered')) {
                    duplicateAadhaars++;
                } else {
                    serverErrors++;
                }
            }
        } catch(err) {
            serverErrors++;
        }
        
        // Update progress text
        if (i % 2 === 0 || i === total - 1) {
            panel.innerHTML = `<span class="scanner-status">Processing bulk ledger entries: ${i + 1} / ${total}...</span>`;
        }
    }
    
    // Refresh GUI Standings
    refreshAllData();
    
    // Render final summary dashboard
    panel.innerHTML = `
        <div class="import-summary-title">Bulk Import Completed</div>
        <div class="import-summary-row">
            <span>Total records processed:</span>
            <strong>${total}</strong>
        </div>
        <div class="import-summary-row" style="border-bottom: 1px solid var(--border); padding-bottom: 5px;">
            <span>Successfully Registered (SQL synced):</span>
            <strong class="text-green">${registered}</strong>
        </div>
        <div class="import-summary-row" style="margin-top: 4px;">
            <span>Duplicate Voter ID alerts:</span>
            <span class="${duplicateIds > 0 ? 'text-red font-semibold' : 'text-muted'}">${duplicateIds}</span>
        </div>
        <div class="import-summary-row">
            <span>Duplicate Aadhaar card alerts:</span>
            <span class="${duplicateAadhaars > 0 ? 'text-red font-semibold' : 'text-muted'}">${duplicateAadhaars}</span>
        </div>
        <div class="import-summary-row">
            <span>Invalid Aadhaar digit formatting:</span>
            <span class="${formatFailures > 0 ? 'text-red font-semibold' : 'text-muted'}">${formatFailures}</span>
        </div>
        <div class="import-summary-row">
            <span>Server connection timeouts:</span>
            <span class="${serverErrors > 0 ? 'text-red' : 'text-muted'}">${serverErrors}</span>
        </div>
    `;
}

function triggerDownloadBlob(content, filename, contentType) {
    const blob = new Blob([content], { type: contentType });
    const url = URL.createObjectURL(blob);
    const a = document.createElement('a');
    a.href = url;
    a.download = filename;
    a.click();
    URL.revokeObjectURL(url);
}

// ── Cryptographic SHA-256 Voter Pass & QR Generator ──
async function generateVoterIDCard(voter) {
    const wrap = $('voter-id-card-wrap');
    if (!wrap) return;
    
    // Unhide ID Card card
    wrap.classList.remove('hidden');
    
    // 1. Fill Text credentials
    setText('vic-card-id', voter.id);
    setText('vic-card-name', voter.name);
    setText('vic-card-region', `${voter.region} Region`);
    
    // Mask Aadhaar card details for security privacy (e.g. XXXX-XXXX-1234)
    const rawAadhaar = voter.aadhaar || '000000000000';
    const maskedAadhaar = `XXXX-XXXX-${rawAadhaar.slice(-4)}`;
    setText('vic-card-aadhaar', maskedAadhaar);
    
    // 2. Set Status Chip
    const chip = $('vic-status-chip');
    if (chip) {
        if (voter.hasVoted) {
            chip.className = 'vic-status-chip voted';
            chip.textContent = 'BALLOT CAST';
        } else {
            chip.className = 'vic-status-chip';
            chip.textContent = 'ELIGIBLE';
        }
    }
    
    // 3. Generate Cryptographic Signature Hash (SHA-256)
    try {
        const credentialsString = `${voter.id}:${voter.name}:${rawAadhaar}:${voter.hasVoted ? 'voted' : 'eligible'}`;
        const encoder = new TextEncoder();
        const data = encoder.encode(credentialsString);
        const hashBuffer = await crypto.subtle.digest('SHA-256', data);
        const hashArray = Array.from(new Uint8Array(hashBuffer));
        const hashHex = hashArray.map(b => b.toString(16).padStart(2, '0')).join('');
        
        setText('vic-card-signature', hashHex);
        
        // 4. Render Vector QR Code on Canvas containing encrypted pass data
        drawSecureQRCode('vic-qr-canvas', hashHex.slice(0, 24));
    } catch(err) {
        setText('vic-card-signature', 'SIGNATURE_COMPUTE_FAILED_OFFLINE');
    }

    // 5. Add Holographic Card Shine Rotation Effect on Mouse Move
    const cardEl = $('voter-id-card-render');
    if (cardEl) {
        cardEl.addEventListener('mousemove', e => {
            const rect = cardEl.getBoundingClientRect();
            const x = e.clientX - rect.left; // x position within the element.
            const y = e.clientY - rect.top;  // y position within the element.
            cardEl.style.setProperty('--x', `${x}px`);
            cardEl.style.setProperty('--y', `${y}px`);
        });
    }
}

// Draw a stylized vector QR code grid on canvas
function drawSecureQRCode(canvasId, textSeed) {
    const canvas = $(canvasId);
    if (!canvas) return;
    const ctx = canvas.getContext('2d');
    
    const size = canvas.width;
    ctx.clearRect(0, 0, size, size);
    
    // Draw white background
    ctx.fillStyle = '#ffffff';
    ctx.fillRect(0, 0, size, size);
    
    // Simple deterministic PRNG based on text hash seed to draw unique patterns per voter
    let seed = 0;
    for (let i = 0; i < textSeed.length; i++) {
        seed += textSeed.charCodeAt(i);
    }
    const pseudoRandom = () => {
        const x = Math.sin(seed++) * 10000;
        return x - Math.floor(x);
    };
    
    const gridSize = 15; // 15x15 QR matrix
    const cellSize = size / gridSize;
    
    ctx.fillStyle = '#090b10'; // QR dark block color
    
    // Draw alignment target corners (traditional QR squares at top-left, top-right, bottom-left)
    function drawTarget(x, y) {
        ctx.fillRect(x * cellSize, y * cellSize, 4 * cellSize, 4 * cellSize);
        ctx.fillStyle = '#ffffff';
        ctx.fillRect((x + 1) * cellSize, (y + 1) * cellSize, 2 * cellSize, 2 * cellSize);
        ctx.fillStyle = '#090b10';
        ctx.fillRect((x + 1.5) * cellSize, (y + 1.5) * cellSize, cellSize, cellSize);
    }
    
    // Fill background cells pseudo-randomly based on text seed
    for (let r = 0; r < gridSize; r++) {
        for (let c = 0; c < gridSize; c++) {
            // Skip target corner areas
            if ((r < 4 && c < 4) || (r < 4 && c >= gridSize - 4) || (r >= gridSize - 4 && c < 4)) {
                continue;
            }
            if (pseudoRandom() > 0.45) {
                ctx.fillRect(c * cellSize, r * cellSize, cellSize + 0.5, cellSize + 0.5);
            }
        }
    }
    
    // Draw the 3 alignment squares
    drawTarget(0, 0); // Top Left
    drawTarget(gridSize - 4, 0); // Top Right
    drawTarget(0, gridSize - 4); // Bottom Left
}
