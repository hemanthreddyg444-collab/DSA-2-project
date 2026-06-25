import java.util.*;
import java.io.*;
import java.net.*;
import java.nio.file.*;
import java.sql.*;
import java.util.Properties;
import com.sun.net.httpserver.*;

public class SecureVote {

    // ==========================================
    // DATABASE MANAGER  (PostgreSQL / pgAdmin)
    // ==========================================
    static class DatabaseManager {
        private static Connection conn = null;
        private static boolean available = false;

        static class DriverShim implements Driver {
            private Driver driver;
            DriverShim(Driver d) { this.driver = d; }
            public boolean acceptsURL(String u) throws SQLException { return this.driver.acceptsURL(u); }
            public Connection connect(String u, Properties p) throws SQLException { return this.driver.connect(u, p); }
            public int getMajorVersion() { return this.driver.getMajorVersion(); }
            public int getMinorVersion() { return this.driver.getMinorVersion(); }
            public DriverPropertyInfo[] getPropertyInfo(String u, Properties p) throws SQLException { return this.driver.getPropertyInfo(u, p); }
            public boolean jdbcCompliant() { return this.driver.jdbcCompliant(); }
            public java.util.logging.Logger getParentLogger() throws SQLFeatureNotSupportedException { return this.driver.getParentLogger(); }
        }

        static void loadDriverDynamically() {
            try {
                File currentDir = new File(".");
                File[] files = currentDir.listFiles((dir, name) -> name.startsWith("postgresql-") && name.endsWith(".jar"));
                if (files != null && files.length > 0) {
                    File jarFile = files[0];
                    URL jarUrl = jarFile.toURI().toURL();
                    URLClassLoader loader = new URLClassLoader(new URL[]{jarUrl}, DatabaseManager.class.getClassLoader());
                    Class<?> driverClass = Class.forName("org.postgresql.Driver", true, loader);
                    Driver driver = (Driver) driverClass.getDeclaredConstructor().newInstance();
                    DriverManager.registerDriver(new DriverShim(driver));
                    System.out.println("[DB] Dynamically loaded JDBC driver from " + jarFile.getName());
                } else {
                    System.err.println("[DB] Local postgresql JAR not found in current directory.");
                }
            } catch (Exception e) {
                System.err.println("[DB] Dynamic driver load failed: " + e.getMessage());
            }
        }

        /** Load db.properties, open a connection, ensure schema exists. */
        static void init() {
            try {
                // Load config
                Properties props = new Properties();
                File cfg = new File("db.properties");
                if (!cfg.exists()) { System.err.println("[DB] db.properties not found — using in-memory mode."); return; }
                props.load(new FileInputStream(cfg));

                String host   = props.getProperty("db.host",     "localhost");
                String port   = props.getProperty("db.port",     "5432");
                String dbName = props.getProperty("db.name",     "securevote");
                String user   = props.getProperty("db.user",     "postgres");
                String pass   = props.getProperty("db.password", "");

                // Register driver explicitly (works when JAR is on classpath)
                try {
                    Class.forName("org.postgresql.Driver");
                } catch (ClassNotFoundException e) {
                    loadDriverDynamically();
                }

                String url = String.format("jdbc:postgresql://%s:%s/%s", host, port, dbName);
                conn = DriverManager.getConnection(url, user, pass);
                conn.setAutoCommit(true);
                available = true;
                System.out.println("[DB] [OK] Connected to PostgreSQL database '" + dbName + "' at " + host + ":" + port);
                
                // Ensure aadhaar column exists
                try (Statement st = conn.createStatement()) {
                    st.execute("ALTER TABLE voters ADD COLUMN IF NOT EXISTS aadhaar VARCHAR(12) DEFAULT ''");
                } catch (Exception e) {
                    System.err.println("[DB] Ensure aadhaar column: " + e.getMessage());
                }
            } catch (Exception e) {
                System.err.println("[DB] [ERROR] Connection failed: " + e.getMessage());
                System.err.println("[DB]   Running in IN-MEMORY mode (data won't persist).");
                available = false;
            }
        }

        static boolean isAvailable() { return available && conn != null; }

        // ── Candidates ─────────────────────────────────────────
        static List<CandidateVote> loadCandidates() {
            List<CandidateVote> list = new ArrayList<>();
            if (!isAvailable()) return list;
            // Retrieve votes directly from the candidates table to preserve seeded votes
            String sql = "SELECT name, votes FROM candidates ORDER BY votes DESC";
            try (Statement st = conn.createStatement();
                 ResultSet rs = st.executeQuery(sql)) {
                while (rs.next()) {
                    String name  = rs.getString("name");
                    int    count = rs.getInt("votes");
                    list.add(new CandidateVote(name, count));
                }
            } catch (Exception e) { System.err.println("[DB] loadCandidates: " + e.getMessage()); }
            return list;
        }

        static void upsertCandidate(String name, int votes) {
            if (!isAvailable()) return;
            try (PreparedStatement ps = conn.prepareStatement(
                    "INSERT INTO candidates(name,votes) VALUES(?,?) ON CONFLICT(name) DO UPDATE SET votes=?")) {
                ps.setString(1, name); ps.setInt(2, votes); ps.setInt(3, votes);
                ps.executeUpdate();
            } catch (Exception e) { System.err.println("[DB] upsertCandidate: " + e.getMessage()); }
        }

        static void incrementCandidateVote(String name) {
            if (!isAvailable()) return;
            try (PreparedStatement ps = conn.prepareStatement(
                    "UPDATE candidates SET votes = votes + 1 WHERE name = ?")) {
                ps.setString(1, name); ps.executeUpdate();
            } catch (Exception e) { System.err.println("[DB] incrementCandidateVote: " + e.getMessage()); }
        }

        static void deleteCandidate(String name) {
            if (!isAvailable()) return;
            try (PreparedStatement ps = conn.prepareStatement("DELETE FROM candidates WHERE name=?")) {
                ps.setString(1, name); ps.executeUpdate();
            } catch (Exception e) { System.err.println("[DB] deleteCandidate: " + e.getMessage()); }
        }

        // ── Voters ─────────────────────────────────────────────
        static List<VoterRecord> loadVoters() {
            List<VoterRecord> list = new ArrayList<>();
            if (!isAvailable()) return list;
            try (Statement st = conn.createStatement();
                 ResultSet rs = st.executeQuery("SELECT id,name,region,aadhaar,has_voted,voted_candidate FROM voters ORDER BY id")) {
                while (rs.next()) {
                    VoterRecord vr = new VoterRecord(rs.getInt("id"), rs.getString("name"), rs.getString("region"), rs.getString("aadhaar"));
                    vr.hasVoted       = rs.getBoolean("has_voted");
                    String vc         = rs.getString("voted_candidate");
                    vr.votedCandidate = (vc != null) ? vc : "None";
                    list.add(vr);
                }
            } catch (Exception e) { System.err.println("[DB] loadVoters: " + e.getMessage()); }
            return list;
        }

        static void insertVoter(VoterRecord vr) {
            if (!isAvailable()) return;
            try (PreparedStatement ps = conn.prepareStatement(
                    "INSERT INTO voters(id,name,region,aadhaar) VALUES(?,?,?,?) ON CONFLICT(id) DO NOTHING")) {
                ps.setInt(1, vr.id); ps.setString(2, vr.name); ps.setString(3, vr.region); ps.setString(4, vr.aadhaar);
                ps.executeUpdate();
            } catch (Exception e) { System.err.println("[DB] insertVoter: " + e.getMessage()); }
        }

        static void deleteVoter(int id) {
            if (!isAvailable()) return;
            try (PreparedStatement ps = conn.prepareStatement("DELETE FROM voters WHERE id=?")) {
                ps.setInt(1, id); ps.executeUpdate();
            } catch (Exception e) { System.err.println("[DB] deleteVoter: " + e.getMessage()); }
        }

        static void ensureCandidateExists(String name) {
            if (!isAvailable()) return;
            try (PreparedStatement ps = conn.prepareStatement(
                    "INSERT INTO candidates(name, votes) VALUES(?, 0) ON CONFLICT(name) DO NOTHING")) {
                ps.setString(1, name);
                ps.executeUpdate();
            } catch (Exception e) { System.err.println("[DB] ensureCandidateExists: " + e.getMessage()); }
        }

        static void castVote(int voterId, String candidateName) {
            if (!isAvailable()) return;
            ensureCandidateExists(candidateName);
            try {
                // Mark voter as voted
                try (PreparedStatement ps = conn.prepareStatement(
                        "UPDATE voters SET has_voted=TRUE, voted_candidate=? WHERE id=?")) {
                    ps.setString(1, candidateName); ps.setInt(2, voterId); ps.executeUpdate();
                }
                // Increment candidate votes
                incrementCandidateVote(candidateName);
                // Log in audit table
                try (PreparedStatement ps = conn.prepareStatement(
                        "INSERT INTO votes(voter_id, candidate_name) VALUES(?,?)")) {
                    ps.setInt(1, voterId); ps.setString(2, candidateName); ps.executeUpdate();
                }
            } catch (Exception e) { System.err.println("[DB] castVote: " + e.getMessage()); }
        }

        static void clearAll() {
            if (!isAvailable()) return;
            try (Statement st = conn.createStatement()) {
                st.execute("DELETE FROM votes");
                st.execute("UPDATE voters SET has_voted=FALSE, voted_candidate=NULL");
                st.execute("UPDATE candidates SET votes=0");
                // Re-seed
                st.execute("DELETE FROM candidates");
                st.execute("DELETE FROM voters");
                st.execute("INSERT INTO candidates(name,symbol,party_color,votes) VALUES('Party A','\uD83C\uDF39','#e63946',1500),('Party B','\u26A1','#3a86ff',1800)");
                st.execute("INSERT INTO voters(id,name,region) VALUES(10015,'Alice Cooper','North'),(10002,'Bob Miller','East'),(10034,'Charlie Sheen','West'),(10009,'Diana Prince','South')");
                System.out.println("[DB] [OK] Database reset to default sample data.");
            } catch (Exception e) { System.err.println("[DB] clearAll: " + e.getMessage()); }
        }
    }

    // ==========================================
    // MODULE 1: TREES & BALANCED STRUCTURES
    // ==========================================

    static class VoterRecord {
        int id;
        String name;
        String region;
        String aadhaar = "";
        String votedCandidate = "None";
        boolean hasVoted = false;

        VoterRecord(int id, String name, String region) {
            this(id, name, region, "");
        }

        VoterRecord(int id, String name, String region, String aadhaar) {
            this.id = id;
            this.name = name;
            this.region = region;
            this.aadhaar = (aadhaar != null) ? aadhaar : "";
        }

        @Override
        public String toString() {
            return "ID: " + id + " | Name: " + name + " | Region: " + region + " | Aadhaar: " + (aadhaar.isEmpty() ? "N/A" : aadhaar) + " | Voted: " + (hasVoted ? votedCandidate : "No");
        }
    }

    static class CandidateVote {
        String name;
        int votes;

        CandidateVote(String name, int votes) {
            this.name = name;
            this.votes = votes;
        }

        @Override
        public String toString() {
            return name + ": " + votes;
        }
    }

    // BST Nodes for Voter records
    static class BSTNode {
        VoterRecord record;
        BSTNode left, right;
        BSTNode(VoterRecord r) { this.record = r; }
    }

    static boolean isAadhaarRegistered(String aadhaar) {
        if (aadhaar == null || aadhaar.trim().isEmpty()) return false;
        String trimmed = aadhaar.trim();
        for (VoterRecord vr : voterList) {
            if (vr.aadhaar.equals(trimmed)) return true;
        }
        return false;
    }

    static int bstCompareCount = 0; // Complexity analysis counter

    static BSTNode bstInsert(BSTNode root, VoterRecord r) {
        if (root == null) return new BSTNode(r);
        bstCompareCount++;
        if (r.id < root.record.id) {
            root.left = bstInsert(root.left, r);
        } else if (r.id > root.record.id) {
            root.right = bstInsert(root.right, r);
        }
        return root;
    }

    static VoterRecord bstSearch(BSTNode root, int id) {
        if (root == null) return null;
        bstCompareCount++;
        if (root.record.id == id) return root.record;
        if (id < root.record.id) return bstSearch(root.left, id);
        return bstSearch(root.right, id);
    }

    static BSTNode bstDelete(BSTNode root, int id) {
        if (root == null) return null;
        if (id < root.record.id) {
            root.left = bstDelete(root.left, id);
        } else if (id > root.record.id) {
            root.right = bstDelete(root.right, id);
        } else {
            // Node found
            if (root.left == null) return root.right;
            if (root.right == null) return root.left;
            
            // Two children case: Get inorder successor
            BSTNode successor = bstMin(root.right);
            root.record = successor.record;
            root.right = bstDelete(root.right, successor.record.id);
        }
        return root;
    }

    static BSTNode bstMin(BSTNode root) {
        while (root.left != null) root = root.left;
        return root;
    }

    // BST Traversals
    static void bstInorder(BSTNode root, List<VoterRecord> list) {
        if (root == null) return;
        bstInorder(root.left, list);
        list.add(root.record);
        bstInorder(root.right, list);
    }

    static void bstPreorder(BSTNode root, List<VoterRecord> list) {
        if (root == null) return;
        list.add(root.record);
        bstPreorder(root.left, list);
        bstPreorder(root.right, list);
    }

    static void bstPostorder(BSTNode root, List<VoterRecord> list) {
        if (root == null) return;
        bstPostorder(root.left, list);
        bstPostorder(root.right, list);
        list.add(root.record);
    }

    static void bstLevelOrder(BSTNode root, List<VoterRecord> list) {
        if (root == null) return;
        Queue<BSTNode> q = new LinkedList<>();
        q.add(root);
        while (!q.isEmpty()) {
            BSTNode curr = q.poll();
            list.add(curr.record);
            if (curr.left != null) q.add(curr.left);
            if (curr.right != null) q.add(curr.right);
        }
    }

    static int getBSTHeight(BSTNode node) {
        if (node == null) return 0;
        return 1 + Math.max(getBSTHeight(node.left), getBSTHeight(node.right));
    }

    // AVL Nodes for Balanced Candidate records
    static class AVLNode {
        CandidateVote data;
        int height = 1;
        AVLNode left, right;
        AVLNode(CandidateVote d) { this.data = d; }
    }

    static int getAVLHeight(AVLNode n) { return n == null ? 0 : n.height; }
    static int getAVLBalance(AVLNode n) { return n == null ? 0 : getAVLHeight(n.left) - getAVLHeight(n.right); }

    static AVLNode rightRotate(AVLNode y) {
        AVLNode x = y.left;
        AVLNode T2 = x.right;
        x.right = y;
        y.left = T2;
        y.height = Math.max(getAVLHeight(y.left), getAVLHeight(y.right)) + 1;
        x.height = Math.max(getAVLHeight(x.left), getAVLHeight(x.right)) + 1;
        return x;
    }

    static AVLNode leftRotate(AVLNode x) {
        AVLNode y = x.right;
        AVLNode T2 = y.left;
        y.left = x;
        x.right = T2;
        x.height = Math.max(getAVLHeight(x.left), getAVLHeight(x.right)) + 1;
        y.height = Math.max(getAVLHeight(y.left), getAVLHeight(y.right)) + 1;
        return y;
    }

    static AVLNode avlInsert(AVLNode node, CandidateVote data) {
        if (node == null) return new AVLNode(data);
        int cmp = data.name.compareTo(node.data.name);
        if (cmp < 0) {
            node.left = avlInsert(node.left, data);
        } else if (cmp > 0) {
            node.right = avlInsert(node.right, data);
        } else {
            node.data.votes = data.votes;
            return node;
        }
        node.height = 1 + Math.max(getAVLHeight(node.left), getAVLHeight(node.right));
        int balance = getAVLBalance(node);

        // LL
        if (balance > 1 && data.name.compareTo(node.left.data.name) < 0) return rightRotate(node);
        // RR
        if (balance < -1 && data.name.compareTo(node.right.data.name) > 0) return leftRotate(node);
        // LR
        if (balance > 1 && data.name.compareTo(node.left.data.name) > 0) {
            node.left = leftRotate(node.left);
            return rightRotate(node);
        }
        // RL
        if (balance < -1 && data.name.compareTo(node.right.data.name) < 0) {
            node.right = rightRotate(node.right);
            return leftRotate(node);
        }
        return node;
    }

    static AVLNode avlDelete(AVLNode root, String name) {
        if (root == null) return null;
        int cmp = name.compareTo(root.data.name);
        if (cmp < 0) {
            root.left = avlDelete(root.left, name);
        } else if (cmp > 0) {
            root.right = avlDelete(root.right, name);
        } else {
            // Found node to delete
            if (root.left == null) return root.right;
            if (root.right == null) return root.left;
            
            AVLNode successor = avlMin(root.right);
            root.data = successor.data;
            root.right = avlDelete(root.right, successor.data.name);
        }
        if (root == null) return null;
        root.height = Math.max(getAVLHeight(root.left), getAVLHeight(root.right)) + 1;
        int balance = getAVLBalance(root);

        // LL
        if (balance > 1 && getAVLBalance(root.left) >= 0) return rightRotate(root);
        // LR
        if (balance > 1 && getAVLBalance(root.left) < 0) {
            root.left = leftRotate(root.left);
            return rightRotate(root);
        }
        // RR
        if (balance < -1 && getAVLBalance(root.right) <= 0) return leftRotate(root);
        // RL
        if (balance < -1 && getAVLBalance(root.right) > 0) {
            root.right = rightRotate(root.right);
            return leftRotate(root);
        }
        return root;
    }

    static AVLNode avlMin(AVLNode root) {
        while (root.left != null) root = root.left;
        return root;
    }

    static CandidateVote avlSearch(AVLNode root, String name) {
        AVLNode curr = root;
        while (curr != null) {
            int cmp = name.compareTo(curr.data.name);
            if (cmp == 0) return curr.data;
            curr = cmp < 0 ? curr.left : curr.right;
        }
        return null;
    }

    static void avlInorder(AVLNode root, List<CandidateVote> list) {
        if (root == null) return;
        avlInorder(root.left, list);
        list.add(root.data);
        avlInorder(root.right, list);
    }


    // ==========================================
    // MODULE 2: MULTIWAY TREES & RANGE QUERIES
    // ==========================================

    // B-Tree Node & Structure
    static class BTreeNode {
        int[] keys;
        BTreeNode[] children;
        int n;
        boolean leaf;
        BTreeNode(int t, boolean leaf) {
            this.keys = new int[2 * t - 1];
            this.children = new BTreeNode[2 * t];
            this.n = 0;
            this.leaf = leaf;
        }
    }

    static class BTree {
        BTreeNode root;
        int t; // Minimum degree
        BTree(int t) { this.t = t; }

        void insert(int key) {
            if (root == null) {
                root = new BTreeNode(t, true);
                root.keys[0] = key;
                root.n = 1;
                return;
            }
            if (root.n == 2 * t - 1) {
                BTreeNode s = new BTreeNode(t, false);
                s.children[0] = root;
                splitChild(s, 0, root);
                int i = 0;
                if (s.keys[0] < key) i++;
                insertNonFull(s.children[i], key);
                root = s;
            } else {
                insertNonFull(root, key);
            }
        }

        void insertNonFull(BTreeNode node, int key) {
            int i = node.n - 1;
            if (node.leaf) {
                while (i >= 0 && node.keys[i] > key) {
                    node.keys[i + 1] = node.keys[i];
                    i--;
                }
                node.keys[i + 1] = key;
                node.n++;
            } else {
                while (i >= 0 && node.keys[i] > key) i--;
                i++;
                if (node.children[i].n == 2 * t - 1) {
                    splitChild(node, i, node.children[i]);
                    if (node.keys[i] < key) i++;
                }
                insertNonFull(node.children[i], key);
            }
        }

        void splitChild(BTreeNode parent, int i, BTreeNode child) {
            BTreeNode z = new BTreeNode(t, child.leaf);
            z.n = t - 1;
            for (int j = 0; j < t - 1; j++) z.keys[j] = child.keys[j + t];
            if (!child.leaf) {
                for (int j = 0; j < t; j++) z.children[j] = child.children[j + t];
            }
            child.n = t - 1;
            for (int j = parent.n; j >= i + 1; j--) parent.children[j + 1] = parent.children[j];
            parent.children[i + 1] = z;
            for (int j = parent.n - 1; j >= i; j--) parent.keys[j + 1] = parent.keys[j];
            parent.keys[i] = child.keys[t - 1];
            parent.n++;
        }

        void printTree(BTreeNode node, int indent) {
            if (node == null) return;
            for (int i = 0; i < indent; i++) System.out.print("  ");
            System.out.print("[");
            for (int i = 0; i < node.n; i++) System.out.print(node.keys[i] + (i < node.n - 1 ? ", " : ""));
            System.out.println("]");
            if (!node.leaf) {
                for (int i = 0; i <= node.n; i++) printTree(node.children[i], indent + 1);
            }
        }
    }

    // B+ Tree Node & Structure
    static class BPlusTree {
        static class Node {
            boolean isLeaf;
            int n;
            int[] keys;
            Node(boolean isLeaf) {
                this.isLeaf = isLeaf;
                this.keys = new int[4]; // Order 3/4 overflow
                this.n = 0;
            }
        }
        
        static class LeafNode extends Node {
            String[] values;
            LeafNode next;
            LeafNode prev;
            LeafNode() {
                super(true);
                this.values = new String[4];
            }
        }
        
        static class InternalNode extends Node {
            Node[] children;
            InternalNode() {
                super(false);
                this.children = new Node[5];
            }
        }
        
        Node root = new LeafNode();
        LeafNode leafHead = (LeafNode) root;
        
        void insert(int key, String value) {
            Node r = root;
            if (r.n == 3) {
                InternalNode s = new InternalNode();
                root = s;
                s.children[0] = r;
                splitChild(s, 0, r);
                insertNonFull(s, key, value);
            } else {
                insertNonFull(r, key, value);
            }
        }
        
        void splitChild(InternalNode parent, int i, Node child) {
            if (child.isLeaf) {
                LeafNode c = (LeafNode) child;
                LeafNode z = new LeafNode();
                z.n = 1;
                z.keys[0] = c.keys[2];
                z.values[0] = c.values[2];
                c.n = 2;
                c.keys[2] = 0;
                c.values[2] = null;
                
                z.next = c.next;
                if (c.next != null) c.next.prev = z;
                c.next = z;
                z.prev = c;
                
                for (int j = parent.n; j >= i + 1; j--) parent.children[j + 1] = parent.children[j];
                parent.children[i + 1] = z;
                for (int j = parent.n - 1; j >= i; j--) parent.keys[j + 1] = parent.keys[j];
                parent.keys[i] = z.keys[0];
                parent.n++;
            } else {
                InternalNode c = (InternalNode) child;
                InternalNode z = new InternalNode();
                z.n = 1;
                z.keys[0] = c.keys[2];
                z.children[0] = c.children[2];
                z.children[1] = c.children[3];
                c.n = 1;
                c.keys[2] = 0;
                c.children[2] = null;
                c.children[3] = null;
                
                for (int j = parent.n; j >= i + 1; j--) parent.children[j + 1] = parent.children[j];
                parent.children[i + 1] = z;
                for (int j = parent.n - 1; j >= i; j--) parent.keys[j + 1] = parent.keys[j];
                parent.keys[i] = c.keys[1];
                parent.n++;
            }
        }
        
        void insertNonFull(Node node, int key, String value) {
            if (node.isLeaf) {
                LeafNode leaf = (LeafNode) node;
                int i = leaf.n - 1;
                while (i >= 0 && leaf.keys[i] > key) {
                    leaf.keys[i + 1] = leaf.keys[i];
                    leaf.values[i + 1] = leaf.values[i];
                    i--;
                }
                leaf.keys[i + 1] = key;
                leaf.values[i + 1] = value;
                leaf.n++;
            } else {
                InternalNode internal = (InternalNode) node;
                int i = internal.n - 1;
                while (i >= 0 && internal.keys[i] > key) i--;
                i++;
                if (internal.children[i].n == 3) {
                    splitChild(internal, i, internal.children[i]);
                    if (internal.keys[i] < key) i++;
                }
                insertNonFull(internal.children[i], key, value);
            }
        }
        
        List<String> rangeQuery(int min, int max) {
            List<String> results = new ArrayList<>();
            LeafNode curr = leafHead;
            while (curr != null) {
                for (int i = 0; i < curr.n; i++) {
                    if (curr.keys[i] >= min && curr.keys[i] <= max) {
                        results.add(curr.keys[i] + ": " + curr.values[i]);
                    }
                }
                curr = curr.next;
            }
            return results;
        }
    }

    // Segment Tree with Lazy Propagation
    static class LazySegmentTree {
        int[] tree;
        int[] lazy;
        int n;

        LazySegmentTree(int[] arr) {
            this.n = arr.length;
            this.tree = new int[4 * n];
            this.lazy = new int[4 * n];
            build(arr, 0, 0, n - 1);
        }

        void build(int[] arr, int node, int start, int end) {
            if (start == end) {
                tree[node] = arr[start];
                return;
            }
            int mid = (start + end) / 2;
            build(arr, 2 * node + 1, start, mid);
            build(arr, 2 * node + 2, mid + 1, end);
            tree[node] = tree[2 * node + 1] + tree[2 * node + 2];
        }

        void updateRange(int l, int r, int val) {
            updateRange(0, 0, n - 1, l, r, val);
        }

        void updateRange(int node, int start, int end, int l, int r, int val) {
            if (lazy[node] != 0) {
                tree[node] += (end - start + 1) * lazy[node];
                if (start != end) {
                    lazy[2 * node + 1] += lazy[node];
                    lazy[2 * node + 2] += lazy[node];
                }
                lazy[node] = 0;
            }
            if (start > end || start > r || end < l) return;
            if (start >= l && end <= r) {
                tree[node] += (end - start + 1) * val;
                if (start != end) {
                    lazy[2 * node + 1] += val;
                    lazy[2 * node + 2] += val;
                }
                return;
            }
            int mid = (start + end) / 2;
            updateRange(2 * node + 1, start, mid, l, r, val);
            updateRange(2 * node + 2, mid + 1, end, l, r, val);
            tree[node] = tree[2 * node + 1] + tree[2 * node + 2];
        }

        int queryRange(int l, int r) {
            return queryRange(0, 0, n - 1, l, r);
        }

        int queryRange(int node, int start, int end, int l, int r) {
            if (start > end || start > r || end < l) return 0;
            if (lazy[node] != 0) {
                tree[node] += (end - start + 1) * lazy[node];
                if (start != end) {
                    lazy[2 * node + 1] += lazy[node];
                    lazy[2 * node + 2] += lazy[node];
                }
                lazy[node] = 0;
            }
            if (start >= l && end <= r) return tree[node];
            int mid = (start + end) / 2;
            return queryRange(2 * node + 1, start, mid, l, r) + queryRange(2 * node + 2, mid + 1, end, l, r);
        }
    }

    // Fenwick Tree (Binary Indexed Tree)
    static class FenwickTree {
        int[] tree;
        FenwickTree(int n) { tree = new int[n + 1]; }
        void update(int i, int delta) {
            for (; i < tree.length; i += i & -i) tree[i] += delta;
        }
        int query(int i) {
            int sum = 0;
            for (; i > 0; i -= i & -i) sum += tree[i];
            return sum;
        }
        int queryRange(int l, int r) {
            return query(r) - query(l - 1);
        }
    }

    // Tree comparison helpers
    static boolean areBSTIdentical(BSTNode n1, BSTNode n2) {
        if (n1 == null && n2 == null) return true;
        if (n1 == null || n2 == null) return false;
        return n1.record.id == n2.record.id &&
               areBSTIdentical(n1.left, n2.left) &&
               areBSTIdentical(n1.right, n2.right);
    }

    static boolean areBSTIsomorphic(BSTNode n1, BSTNode n2) {
        if (n1 == null && n2 == null) return true;
        if (n1 == null || n2 == null) return false;
        return (areBSTIsomorphic(n1.left, n2.left) && areBSTIsomorphic(n1.right, n2.right)) ||
               (areBSTIsomorphic(n1.left, n2.right) && areBSTIsomorphic(n1.right, n2.left));
    }


    // ==========================================
    // MODULE 3: GRAPH ALGORITHMS & DISJOINT SETS
    // ==========================================

    static class Edge {
        String src, dest;
        int weight;
        Edge(String s, String d, int w) { src = s; dest = d; weight = w; }
    }

    static class Graph {
        List<String> nodes = new ArrayList<>();
        Map<String, List<Edge>> adjList = new HashMap<>();
        int[][] adjMatrix;

        void addNode(String name) {
            if (!nodes.contains(name)) {
                nodes.add(name);
                adjList.put(name, new ArrayList<>());
            }
        }

        int getIndex(String name) { return nodes.indexOf(name); }

        void addEdge(String u, String v, int w) {
            addNode(u);
            addNode(v);
            adjList.get(u).add(new Edge(u, v, w));
            adjList.get(v).add(new Edge(v, u, w)); // undirected
        }

        void removeEdge(String u, String v) {
            if (adjList.containsKey(u)) {
                adjList.get(u).removeIf(e -> e.dest.equals(v));
            }
            if (adjList.containsKey(v)) {
                adjList.get(v).removeIf(e -> e.dest.equals(u));
            }
        }

        void removeNode(String name) {
            nodes.remove(name);
            adjList.remove(name);
            for (String u : adjList.keySet()) {
                adjList.get(u).removeIf(e -> e.dest.equals(name));
            }
        }

        void buildMatrix() {
            int n = nodes.size();
            adjMatrix = new int[n][n];
            for (int[] row : adjMatrix) Arrays.fill(row, 0);
            for (String u : adjList.keySet()) {
                int ui = getIndex(u);
                for (Edge e : adjList.get(u)) {
                    int vi = getIndex(e.dest);
                    adjMatrix[ui][vi] = e.weight;
                }
            }
        }

        void printAdjacencyMatrix() {
            buildMatrix();
            int n = nodes.size();
            System.out.printf("%-12s", "");
            for (String node : nodes) System.out.printf("%-12s", node);
            System.out.println();
            for (int i = 0; i < n; i++) {
                System.out.printf("%-12s", nodes.get(i));
                for (int j = 0; j < n; j++) {
                    System.out.printf("%-12d", adjMatrix[i][j]);
                }
                System.out.println();
            }
        }
    }

    // DSU (Union-Find) with rank and path compression
    static class DSU {
        Map<String, String> parent = new HashMap<>();
        Map<String, Integer> rank = new HashMap<>();

        void makeSet(String u) {
            parent.put(u, u);
            rank.put(u, 0);
        }

        String find(String u) {
            if (!parent.containsKey(u)) makeSet(u);
            if (parent.get(u).equals(u)) return u;
            String root = find(parent.get(u));
            parent.put(u, root); // Path compression
            return root;
        }

        boolean union(String u, String v) {
            String r1 = find(u);
            String r2 = find(v);
            if (r1.equals(r2)) return false;
            int rk1 = rank.getOrDefault(r1, 0);
            int rk2 = rank.getOrDefault(r2, 0);
            if (rk1 < rk2) {
                parent.put(r1, r2);
            } else if (rk1 > rk2) {
                parent.put(r2, r1);
            } else {
                parent.put(r2, r1);
                rank.put(r1, rk1 + 1);
            }
            return true;
        }
    }

    // Traversals & Cycle detection
    static List<String> bfs(Graph g, String start) {
        List<String> visited = new ArrayList<>();
        if (!g.nodes.contains(start)) return visited;
        Queue<String> q = new LinkedList<>();
        q.add(start);
        visited.add(start);
        while (!q.isEmpty()) {
            String u = q.poll();
            for (Edge e : g.adjList.getOrDefault(u, new ArrayList<>())) {
                if (!visited.contains(e.dest)) {
                    visited.add(e.dest);
                    q.add(e.dest);
                }
            }
        }
        return visited;
    }

    static boolean dfsCycle(Graph g, String curr, String parent, Set<String> visited) {
        visited.add(curr);
        for (Edge e : g.adjList.getOrDefault(curr, new ArrayList<>())) {
            if (!visited.contains(e.dest)) {
                if (dfsCycle(g, e.dest, curr, visited)) return true;
            } else if (!e.dest.equals(parent)) {
                return true;
            }
        }
        return false;
    }

    static int countConnectedComponents(Graph g) {
        Set<String> visited = new HashSet<>();
        int count = 0;
        for (String node : g.nodes) {
            if (!visited.contains(node)) {
                count++;
                dfsVisit(g, node, visited);
            }
        }
        return count;
    }

    static void dfsVisit(Graph g, String u, Set<String> visited) {
        visited.add(u);
        for (Edge e : g.adjList.getOrDefault(u, new ArrayList<>())) {
            if (!visited.contains(e.dest)) dfsVisit(g, e.dest, visited);
        }
    }

    // Kruskal's MST
    static List<Edge> kruskalMST(Graph g) {
        List<Edge> edges = new ArrayList<>();
        for (String u : g.adjList.keySet()) {
            for (Edge e : g.adjList.get(u)) {
                // To avoid duplication in undirected graph
                if (e.src.compareTo(e.dest) < 0) edges.add(e);
            }
        }
        edges.sort(Comparator.comparingInt(e -> e.weight));
        DSU dsu = new DSU();
        for (String n : g.nodes) dsu.makeSet(n);
        
        List<Edge> mst = new ArrayList<>();
        for (Edge e : edges) {
            if (dsu.union(e.src, e.dest)) mst.add(e);
        }
        return mst;
    }

    // Prim's MST
    static List<Edge> primMST(Graph g) {
        List<Edge> mst = new ArrayList<>();
        if (g.nodes.isEmpty()) return mst;
        Set<String> visited = new HashSet<>();
        PriorityQueue<Edge> pq = new PriorityQueue<>(Comparator.comparingInt(e -> e.weight));
        
        String start = g.nodes.get(0);
        visited.add(start);
        for (Edge e : g.adjList.getOrDefault(start, new ArrayList<>())) pq.add(e);
        
        while (!pq.isEmpty() && visited.size() < g.nodes.size()) {
            Edge edge = pq.poll();
            if (visited.contains(edge.src) && visited.contains(edge.dest)) continue;
            mst.add(edge);
            String next = visited.contains(edge.src) ? edge.dest : edge.src;
            visited.add(next);
            for (Edge e : g.adjList.getOrDefault(next, new ArrayList<>())) {
                if (!visited.contains(e.dest)) pq.add(e);
            }
        }
        return mst;
    }


    // ==========================================
    // MODULE 4: SHORTEST PATHS & SCHEDULING
    // ==========================================

    static Map<String, Integer> dijkstra(Graph g, String src) {
        Map<String, Integer> dist = new HashMap<>();
        for (String n : g.nodes) dist.put(n, Integer.MAX_VALUE);
        dist.put(src, 0);
        PriorityQueue<String> pq = new PriorityQueue<>(Comparator.comparingInt(dist::get));
        pq.add(src);

        while (!pq.isEmpty()) {
            String u = pq.poll();
            for (Edge e : g.adjList.getOrDefault(u, new ArrayList<>())) {
                if (dist.get(u) + e.weight < dist.get(e.dest)) {
                    dist.put(e.dest, dist.get(u) + e.weight);
                    pq.add(e.dest);
                }
            }
        }
        return dist;
    }

    static Map<String, Integer> bellmanFord(Graph g, String src, boolean[] hasNegativeCycle) {
        Map<String, Integer> dist = new HashMap<>();
        for (String n : g.nodes) dist.put(n, 1000000);
        dist.put(src, 0);

        List<Edge> edges = new ArrayList<>();
        for (String u : g.adjList.keySet()) edges.addAll(g.adjList.get(u));

        int V = g.nodes.size();
        for (int i = 1; i < V; i++) {
            for (Edge e : edges) {
                if (dist.get(e.src) != 1000000 && dist.get(e.src) + e.weight < dist.get(e.dest)) {
                    dist.put(e.dest, dist.get(e.src) + e.weight);
                }
            }
        }

        // Cycle check
        for (Edge e : edges) {
            if (dist.get(e.src) != 1000000 && dist.get(e.src) + e.weight < dist.get(e.dest)) {
                hasNegativeCycle[0] = true;
                break;
            }
        }
        return dist;
    }

    static int[][] floydWarshall(Graph g) {
        int V = g.nodes.size();
        int[][] dist = new int[V][V];
        for (int i = 0; i < V; i++) {
            Arrays.fill(dist[i], 1000000);
            dist[i][i] = 0;
        }
        for (String u : g.adjList.keySet()) {
            int ui = g.getIndex(u);
            for (Edge e : g.adjList.get(u)) {
                int vi = g.getIndex(e.dest);
                dist[ui][vi] = e.weight;
            }
        }
        for (int k = 0; k < V; k++) {
            for (int i = 0; i < V; i++) {
                for (int j = 0; j < V; j++) {
                    if (dist[i][k] + dist[k][j] < dist[i][j]) {
                        dist[i][j] = dist[i][k] + dist[k][j];
                    }
                }
            }
        }
        return dist;
    }

    // Topological Sort scheduling tasks
    static List<Integer> topologicalSort(int n, List<int[]> edges) {
        int[] indegree = new int[n];
        List<List<Integer>> adj = new ArrayList<>();
        for (int i = 0; i < n; i++) adj.add(new ArrayList<>());
        for (int[] e : edges) {
            adj.get(e[0]).add(e[1]);
            indegree[e[1]]++;
        }
        Queue<Integer> q = new LinkedList<>();
        for (int i = 0; i < n; i++) {
            if (indegree[i] == 0) q.add(i);
        }
        List<Integer> order = new ArrayList<>();
        while (!q.isEmpty()) {
            int u = q.poll();
            order.add(u);
            for (int v : adj.get(u)) {
                indegree[v]--;
                if (indegree[v] == 0) q.add(v);
            }
        }
        return order;
    }

    // Kosaraju's Strongly Connected Components
    static class DirectedGraph {
        int V;
        List<List<Integer>> adj = new ArrayList<>();
        DirectedGraph(int V) {
            this.V = V;
            for (int i = 0; i < V; i++) adj.add(new ArrayList<>());
        }
        void addEdge(int u, int v) { adj.get(u).add(v); }
        DirectedGraph transpose() {
            DirectedGraph tg = new DirectedGraph(V);
            for (int u = 0; u < V; u++) {
                for (int v : adj.get(u)) tg.addEdge(v, u);
            }
            return tg;
        }
        void fillOrder(int u, boolean[] visited, Stack<Integer> stack) {
            visited[u] = true;
            for (int v : adj.get(u)) {
                if (!visited[v]) fillOrder(v, visited, stack);
            }
            stack.push(u);
        }
        void dfs(int u, boolean[] visited, List<Integer> list) {
            visited[u] = true;
            list.add(u);
            for (int v : adj.get(u)) {
                if (!visited[v]) dfs(v, visited, list);
            }
        }
        List<List<Integer>> getSCCs() {
            Stack<Integer> stack = new Stack<>();
            boolean[] visited = new boolean[V];
            for (int i = 0; i < V; i++) {
                if (!visited[i]) fillOrder(i, visited, stack);
            }
            DirectedGraph tg = transpose();
            Arrays.fill(visited, false);
            List<List<Integer>> sccs = new ArrayList<>();
            while (!stack.isEmpty()) {
                int u = stack.pop();
                if (!visited[u]) {
                    List<Integer> component = new ArrayList<>();
                    tg.dfs(u, visited, component);
                    sccs.add(component);
                }
            }
            return sccs;
        }
    }


    // ==========================================
    // MODULE 5: SORTING, RANKING & BENCHMARKS
    // ==========================================

    // Voter Merge Sort
    static void mergeSortVoters(List<VoterRecord> arr) {
        if (arr.size() < 2) return;
        int mid = arr.size() / 2;
        List<VoterRecord> l = new ArrayList<>(arr.subList(0, mid));
        List<VoterRecord> r = new ArrayList<>(arr.subList(mid, arr.size()));
        mergeSortVoters(l);
        mergeSortVoters(r);
        int i = 0, j = 0, k = 0;
        while (i < l.size() && j < r.size()) {
            if (l.get(i).id <= r.get(j).id) arr.set(k++, l.get(i++));
            else arr.set(k++, r.get(j++));
        }
        while (i < l.size()) arr.set(k++, l.get(i++));
        while (j < r.size()) arr.set(k++, r.get(j++));
    }

    // Candidate Quick Sort
    static void quickSortCandidates(List<CandidateVote> arr, int low, int high) {
        if (low < high) {
            int pi = partitionCandidates(arr, low, high);
            quickSortCandidates(arr, low, pi - 1);
            quickSortCandidates(arr, pi + 1, high);
        }
    }

    static int partitionCandidates(List<CandidateVote> arr, int low, int high) {
        int pivot = arr.get(high).votes;
        int i = low - 1;
        for (int j = low; j < high; j++) {
            if (arr.get(j).votes >= pivot) { // Descending order
                i++;
                CandidateVote temp = arr.get(i);
                arr.set(i, arr.get(j));
                arr.set(j, temp);
            }
        }
        CandidateVote temp = arr.get(i + 1);
        arr.set(i + 1, arr.get(high));
        arr.set(high, temp);
        return i + 1;
    }

    // Heap Sort Candidates
    static void heapSortCandidates(List<CandidateVote> arr) {
        int n = arr.size();
        for (int i = n / 2 - 1; i >= 0; i--) heapifyCandidates(arr, n, i);
        for (int i = n - 1; i > 0; i--) {
            CandidateVote temp = arr.get(0);
            arr.set(0, arr.get(i));
            arr.set(i, temp);
            heapifyCandidates(arr, i, 0);
        }
    }

    static void heapifyCandidates(List<CandidateVote> arr, int n, int i) {
        int largest = i;
        int l = 2 * i + 1;
        int r = 2 * i + 2;
        if (l < n && arr.get(l).votes > arr.get(largest).votes) largest = l;
        if (r < n && arr.get(r).votes > arr.get(largest).votes) largest = r;
        if (largest != i) {
            CandidateVote swap = arr.get(i);
            arr.set(i, arr.get(largest));
            arr.set(largest, swap);
            heapifyCandidates(arr, n, largest);
        }
    }

    // Radix Sort on integers
    static void radixSortArray(int[] arr) {
        if (arr.length == 0) return;
        int max = arr[0];
        for (int x : arr) if (x > max) max = x;
        for (int exp = 1; max / exp > 0; exp *= 10) {
            int[] output = new int[arr.length];
            int[] count = new int[10];
            for (int x : arr) count[(x / exp) % 10]++;
            for (int i = 1; i < 10; i++) count[i] += count[i - 1];
            for (int i = arr.length - 1; i >= 0; i--) {
                output[count[(arr[i] / exp) % 10] - 1] = arr[i];
                count[(arr[i] / exp) % 10]--;
            }
            System.arraycopy(output, 0, arr, 0, arr.length);
        }
    }

    // Benchmarking Arrays
    static void bubbleSortArray(int[] arr) {
        int n = arr.length;
        for (int i = 0; i < n - 1; i++) {
            boolean swapped = false;
            for (int j = 0; j < n - i - 1; j++) {
                if (arr[j] > arr[j + 1]) {
                    int t = arr[j]; arr[j] = arr[j + 1]; arr[j + 1] = t;
                    swapped = true;
                }
            }
            if (!swapped) break;
        }
    }

    static void mergeSortArray(int[] arr, int l, int r) {
        if (l < r) {
            int m = l + (r - l) / 2;
            mergeSortArray(arr, l, m);
            mergeSortArray(arr, m + 1, r);
            mergeArray(arr, l, m, r);
        }
    }

    static void mergeArray(int[] arr, int l, int m, int r) {
        int n1 = m - l + 1, n2 = r - m;
        int[] L = new int[n1];
        int[] R = new int[n2];
        System.arraycopy(arr, l, L, 0, n1);
        System.arraycopy(arr, m + 1, R, 0, n2);
        int i = 0, j = 0, k = l;
        while (i < n1 && j < n2) {
            if (L[i] <= R[j]) arr[k++] = L[i++];
            else arr[k++] = R[j++];
        }
        while (i < n1) arr[k++] = L[i++];
        while (j < n2) arr[k++] = R[j++];
    }

    static void quickSortArray(int[] arr, int low, int high) {
        if (low < high) {
            int pi = partitionArray(arr, low, high);
            quickSortArray(arr, low, pi - 1);
            quickSortArray(arr, pi + 1, high);
        }
    }

    static int partitionArray(int[] arr, int low, int high) {
        int pivot = arr[high];
        int i = low - 1;
        for (int j = low; j < high; j++) {
            if (arr[j] <= pivot) {
                i++;
                int t = arr[i]; arr[i] = arr[j]; arr[j] = t;
            }
        }
        int t = arr[i + 1]; arr[i + 1] = arr[high]; arr[high] = t;
        return i + 1;
    }

    static void heapSortArray(int[] arr) {
        int n = arr.length;
        for (int i = n / 2 - 1; i >= 0; i--) heapifyArray(arr, n, i);
        for (int i = n - 1; i > 0; i--) {
            int temp = arr[0]; arr[0] = arr[i]; arr[i] = temp;
            heapifyArray(arr, i, 0);
        }
    }

    static void heapifyArray(int[] arr, int n, int i) {
        int largest = i;
        int l = 2 * i + 1, r = 2 * i + 2;
        if (l < n && arr[l] > arr[largest]) largest = l;
        if (r < n && arr[r] > arr[largest]) largest = r;
        if (largest != i) {
            int swap = arr[i]; arr[i] = arr[largest]; arr[largest] = swap;
            heapifyArray(arr, n, largest);
        }
    }

    static int[] generateArray(int size, String type) {
        int[] arr = new int[size];
        Random rand = new Random(42);
        if (type.equals("Random")) {
            for (int i = 0; i < size; i++) arr[i] = rand.nextInt(10000);
        } else if (type.equals("Sorted")) {
            for (int i = 0; i < size; i++) arr[i] = i;
        } else if (type.equals("Reverse")) {
            for (int i = 0; i < size; i++) arr[i] = size - i;
        }
        return arr;
    }

    static void runSortBenchmark() {
        int[] sizes = {100, 1000, 5000};
        System.out.println("\n------------------------------------------------------------------------------");
        System.out.println("                        SORTING PERFORMANCE BENCHMARK (ms)                    ");
        System.out.println("------------------------------------------------------------------------------");
        System.out.printf("%-15s %-12s %-12s %-12s %-12s %-12s\n", "Size/Type", "Bubble", "Merge", "Quick", "Heap", "Radix");
        System.out.println("------------------------------------------------------------------------------");
        for (int size : sizes) {
            String[] types = {"Random", "Sorted", "Reverse"};
            for (String type : types) {
                int[] arr = generateArray(size, type);

                // Bubble Sort (limit to size <= 1000)
                double bubbleTime = -1;
                if (size <= 1000) {
                    int[] copy = Arrays.copyOf(arr, arr.length);
                    long start = System.nanoTime();
                    bubbleSortArray(copy);
                    bubbleTime = (System.nanoTime() - start) / 1e6;
                }

                // Merge Sort
                int[] cMerge = Arrays.copyOf(arr, arr.length);
                long start = System.nanoTime();
                mergeSortArray(cMerge, 0, cMerge.length - 1);
                double mergeTime = (System.nanoTime() - start) / 1e6;

                // Quick Sort
                int[] cQuick = Arrays.copyOf(arr, arr.length);
                start = System.nanoTime();
                quickSortArray(cQuick, 0, cQuick.length - 1);
                double quickTime = (System.nanoTime() - start) / 1e6;

                // Heap Sort
                int[] cHeap = Arrays.copyOf(arr, arr.length);
                start = System.nanoTime();
                heapSortArray(cHeap);
                double heapTime = (System.nanoTime() - start) / 1e6;

                // Radix Sort
                int[] cRadix = Arrays.copyOf(arr, arr.length);
                start = System.nanoTime();
                radixSortArray(cRadix);
                double radixTime = (System.nanoTime() - start) / 1e6;

                String rowLabel = size + " (" + type.substring(0, 3) + ")";
                String bStr = (bubbleTime == -1) ? "N/A" : String.format("%.3f", bubbleTime);
                System.out.printf("%-15s %-12s %-12.3f %-12.3f %-12.3f %-12.3f\n", 
                    rowLabel, bStr, mergeTime, quickTime, heapTime, radixTime);
            }
        }
        System.out.println("------------------------------------------------------------------------------");
    }


    // ==========================================
    // MODULE 6: GREEDY & DYNAMIC PROGRAMMING
    // ==========================================

    // Activity Selection
    static class Activity {
        String name;
        int start, end;
        Activity(String n, int s, int e) { name = n; start = s; end = e; }
    }

    static List<Activity> activitySelection(List<Activity> list) {
        list.sort(Comparator.comparingInt(a -> a.end));
        List<Activity> selected = new ArrayList<>();
        if (list.isEmpty()) return selected;
        selected.add(list.get(0));
        int lastEnd = list.get(0).end;
        for (int i = 1; i < list.size(); i++) {
            if (list.get(i).start >= lastEnd) {
                selected.add(list.get(i));
                lastEnd = list.get(i).end;
            }
        }
        return selected;
    }

    // Fractional Knapsack
    static class KnapsackItem {
        String name;
        double value, weight, ratio;
        KnapsackItem(String name, double value, double weight) {
            this.name = name;
            this.value = value;
            this.weight = weight;
            this.ratio = value / weight;
        }
    }

    static double fractionalKnapsack(List<KnapsackItem> items, double capacity, List<String> allocation) {
        items.sort((a, b) -> Double.compare(b.ratio, a.ratio));
        double totalVal = 0;
        double currWeight = 0;
        for (KnapsackItem item : items) {
            if (currWeight + item.weight <= capacity) {
                currWeight += item.weight;
                totalVal += item.value;
                allocation.add("Take 100% of " + item.name + " (Weight: " + item.weight + ", Value: " + item.value + ")");
            } else {
                double remain = capacity - currWeight;
                if (remain > 0) {
                    double fraction = remain / item.weight;
                    totalVal += item.value * fraction;
                    allocation.add("Take " + String.format("%.1f", fraction * 100) + "% of " + item.name + " (Weight: " + remain + ", Value: " + (item.value * fraction) + ")");
                }
                break;
            }
        }
        return totalVal;
    }

    // Huffman Coding
    static class HuffmanNode {
        char c;
        int freq;
        HuffmanNode left, right;
        HuffmanNode(char c, int freq) { this.c = c; this.freq = freq; }
        HuffmanNode(int freq, HuffmanNode left, HuffmanNode right) {
            this.c = '\0'; this.freq = freq; this.left = left; this.right = right;
        }
    }

    static HuffmanNode buildHuffmanTree(Map<Character, Integer> freqs) {
        PriorityQueue<HuffmanNode> pq = new PriorityQueue<>(Comparator.comparingInt(n -> n.freq));
        for (Map.Entry<Character, Integer> entry : freqs.entrySet()) {
            pq.add(new HuffmanNode(entry.getKey(), entry.getValue()));
        }
        while (pq.size() > 1) {
            HuffmanNode l = pq.poll();
            HuffmanNode r = pq.poll();
            pq.add(new HuffmanNode(l.freq + r.freq, l, r));
        }
        return pq.peek();
    }

    static void buildHuffmanCodes(HuffmanNode root, String code, Map<Character, String> codes) {
        if (root == null) return;
        if (root.left == null && root.right == null) {
            codes.put(root.c, code);
            return;
        }
        buildHuffmanCodes(root.left, code + "0", codes);
        buildHuffmanCodes(root.right, code + "1", codes);
    }

    static String huffmanEncode(String data, Map<Character, String> codes) {
        StringBuilder sb = new StringBuilder();
        for (char c : data.toCharArray()) sb.append(codes.get(c));
        return sb.toString();
    }

    static String huffmanDecode(HuffmanNode root, String encoded) {
        StringBuilder sb = new StringBuilder();
        HuffmanNode curr = root;
        for (char bit : encoded.toCharArray()) {
            curr = (bit == '0') ? curr.left : curr.right;
            if (curr.left == null && curr.right == null) {
                sb.append(curr.c);
                curr = root;
            }
        }
        return sb.toString();
    }

    // Coin Change: Greedy vs DP Decision Matrix
    static List<Integer> coinChangeGreedy(int[] coins, int amount) {
        List<Integer> res = new ArrayList<>();
        // coins should be sorted descending
        for (int coin : coins) {
            while (amount >= coin) {
                amount -= coin;
                res.add(coin);
            }
        }
        if (amount > 0) return null; // failed to make exact change
        return res;
    }

    static int coinChangeTabulation(int[] coins, int amount, List<Integer> selectedCoins) {
        int[] dp = new int[amount + 1];
        int[] parent = new int[amount + 1];
        Arrays.fill(dp, 1000000);
        Arrays.fill(parent, -1);
        dp[0] = 0;
        for (int i = 1; i <= amount; i++) {
            for (int coin : coins) {
                if (coin <= i && dp[i - coin] + 1 < dp[i]) {
                    dp[i] = dp[i - coin] + 1;
                    parent[i] = coin;
                }
            }
        }
        if (dp[amount] >= 1000000) return -1;
        int curr = amount;
        while (curr > 0) {
            selectedCoins.add(parent[curr]);
            curr -= parent[curr];
        }
        return dp[amount];
    }

    static int coinChangeMemoization(int[] coins, int amount, int[] memo) {
        if (amount == 0) return 0;
        if (amount < 0) return 1000000;
        if (memo[amount] != -1) return memo[amount];
        int minCoins = 1000000;
        for (int coin : coins) {
            int res = coinChangeMemoization(coins, amount - coin, memo);
            if (res != 1000000) minCoins = Math.min(minCoins, res + 1);
        }
        memo[amount] = minCoins;
        return minCoins;
    }

    // 0/1 Knapsack
    static int knapsack01(int[] weights, int[] values, int cap) {
        int n = weights.length;
        int[][] dp = new int[n + 1][cap + 1];
        for (int i = 1; i <= n; i++) {
            for (int w = 0; w <= cap; w++) {
                if (weights[i - 1] <= w) {
                    dp[i][w] = Math.max(dp[i - 1][w], dp[i - 1][w - weights[i - 1]] + values[i - 1]);
                } else {
                    dp[i][w] = dp[i - 1][w];
                }
            }
        }
        return dp[n][cap];
    }

    // Longest Common Subsequence
    static int lcs(String s1, String s2) {
        int m = s1.length(), n = s2.length();
        int[][] dp = new int[m + 1][n + 1];
        for (int i = 1; i <= m; i++) {
            for (int j = 1; j <= n; j++) {
                if (s1.charAt(i - 1) == s2.charAt(j - 1)) {
                    dp[i][j] = dp[i - 1][j - 1] + 1;
                } else {
                    dp[i][j] = Math.max(dp[i - 1][j], dp[i][j - 1]);
                }
            }
        }
        return dp[m][n];
    }

    // Longest Increasing Subsequence
    static int lis(int[] arr) {
        if (arr.length == 0) return 0;
        int[] dp = new int[arr.length];
        Arrays.fill(dp, 1);
        int max = 1;
        for (int i = 1; i < arr.length; i++) {
            for (int j = 0; j < i; j++) {
                if (arr[i] > arr[j]) dp[i] = Math.max(dp[i], dp[j] + 1);
            }
            max = Math.max(max, dp[i]);
        }
        return max;
    }

    // Matrix Chain Multiplication
    static int mcm(int[] p) {
        int n = p.length - 1;
        int[][] dp = new int[n + 1][n + 1];
        for (int l = 2; l <= n; l++) {
            for (int i = 1; i <= n - l + 1; i++) {
                int j = i + l - 1;
                dp[i][j] = Integer.MAX_VALUE;
                for (int k = i; k < j; k++) {
                    int q = dp[i][k] + dp[k + 1][j] + p[i - 1] * p[k] * p[j];
                    if (q < dp[i][j]) dp[i][j] = q;
                }
            }
        }
        return dp[1][n];
    }

    // Edit Distance
    static int editDistance(String s1, String s2) {
        int m = s1.length(), n = s2.length();
        int[][] dp = new int[m + 1][n + 1];
        for (int i = 0; i <= m; i++) dp[i][0] = i;
        for (int j = 0; j <= n; j++) dp[0][j] = j;
        for (int i = 1; i <= m; i++) {
            for (int j = 1; j <= n; j++) {
                if (s1.charAt(i - 1) == s2.charAt(j - 1)) {
                    dp[i][j] = dp[i - 1][j - 1];
                } else {
                    dp[i][j] = 1 + Math.min(dp[i - 1][j - 1], Math.min(dp[i - 1][j], dp[i][j - 1]));
                }
            }
        }
        return dp[m][n];
    }


    // ==========================================
    // BACKEND REST API & STATIC SERVING
    // ==========================================

    static BSTNode voterBST = null;
    static AVLNode candidateAVL = null;
    static BTree voterBTree = new BTree(2); // Order 4 (min degree 2)
    static BPlusTree voterBPlusTree = new BPlusTree();
    static int[] regionalVotes = {250, 480, 150, 320, 600, 290};
    static LazySegmentTree segTree = new LazySegmentTree(regionalVotes);
    static FenwickTree fenwickTree = new FenwickTree(6);
    static List<VoterRecord> voterList = new ArrayList<>();
    static List<CandidateVote> candidateList = new ArrayList<>();
    static Graph networkGraph = new Graph();

    static void loadSampleData() {
        // ── Clear in-memory DSA structures ──────────────────────
        voterBST = null;
        voterList.clear();
        voterBTree = new BTree(2);
        voterBPlusTree = new BPlusTree();
        candidateAVL = null;
        candidateList.clear();

        // ── Try loading from PostgreSQL first ────────────────────
        List<VoterRecord>    dbVoters     = DatabaseManager.loadVoters();
        List<CandidateVote>  dbCandidates = DatabaseManager.loadCandidates();

        // Auto-heal database if it has been corrupted with 0 votes due to the previous bug
        boolean allZero = true;
        for (CandidateVote cv : dbCandidates) {
            if (cv.votes > 0) {
                allZero = false;
                break;
            }
        }
        if (DatabaseManager.isAvailable() && (dbCandidates.isEmpty() || allZero)) {
            System.out.println("[DB] [WARNING] Vote counts are zero or empty. Restoring seed data...");
            DatabaseManager.clearAll();
            dbVoters = DatabaseManager.loadVoters();
            dbCandidates = DatabaseManager.loadCandidates();
        }

        if (!dbVoters.isEmpty() || !dbCandidates.isEmpty()) {
            // Populate from DB
            for (VoterRecord vr : dbVoters) {
                voterBST = bstInsert(voterBST, vr);
                voterBTree.insert(vr.id);
                voterBPlusTree.insert(vr.id, vr.name);
                voterList.add(vr);
            }
            for (CandidateVote cv : dbCandidates) {
                candidateAVL = avlInsert(candidateAVL, cv);
                candidateList.add(cv);
            }
            System.out.println("\n[DB] [OK] Loaded " + voterList.size() + " voters, "
                + candidateList.size() + " candidates from PostgreSQL.");
        } else {
            // Fallback: in-memory seed data
            VoterRecord[] vrs = {
                new VoterRecord(10015, "Alice Cooper",  "North"),
                new VoterRecord(10002, "Bob Miller",    "East"),
                new VoterRecord(10034, "Charlie Sheen", "West"),
                new VoterRecord(10009, "Diana Prince",  "South")
            };
            for (VoterRecord vr : vrs) {
                voterBST = bstInsert(voterBST, vr);
                voterBTree.insert(vr.id);
                voterBPlusTree.insert(vr.id, vr.name);
                voterList.add(vr);
                DatabaseManager.insertVoter(vr);
            }
            String[] cNames = {"Party A", "Party B"};
            int[]    cVotes = {1500, 1800};
            for (int i = 0; i < cNames.length; i++) {
                CandidateVote cv = new CandidateVote(cNames[i], cVotes[i]);
                candidateAVL = avlInsert(candidateAVL, cv);
                candidateList.add(cv);
                DatabaseManager.upsertCandidate(cNames[i], cVotes[i]);
            }
            System.out.println("\n[OK] Sample data seeded to memory & PostgreSQL.");
        }

        // ── Segment & Fenwick trees (always from regionalVotes) ──
        segTree = new LazySegmentTree(regionalVotes);
        for (int i = 0; i < 6; i++) {
            fenwickTree.update(i + 1, regionalVotes[i] - fenwickTree.queryRange(i + 1, i + 1));
        }

        // ── Graph network ────────────────────────────────────────
        networkGraph = new Graph();
        networkGraph.addEdge("HQ",        "North_Hub",  10);
        networkGraph.addEdge("HQ",        "South_Hub",  15);
        networkGraph.addEdge("North_Hub", "Station_1",  12);
        networkGraph.addEdge("South_Hub", "Station_2",   8);
        networkGraph.addEdge("Station_1", "Station_3",   5);
        networkGraph.addEdge("Station_2", "Station_3",  14);
        networkGraph.buildMatrix();
    }

    // JSON String serialization helpers
    static String escapeJson(String s) {
        if (s == null) return "";
        return s.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n").replace("\r", "\\r");
    }

    static String stringListToJson(List<String> list) {
        StringBuilder sb = new StringBuilder("[");
        for (int i = 0; i < list.size(); i++) {
            sb.append("\"").append(escapeJson(list.get(i))).append("\"");
            if (i < list.size() - 1) sb.append(",");
        }
        sb.append("]");
        return sb.toString();
    }

    static String voterListToJson(List<VoterRecord> list) {
        StringBuilder sb = new StringBuilder("[");
        for (int i = 0; i < list.size(); i++) {
            VoterRecord r = list.get(i);
            sb.append(String.format("{\"id\":%d,\"name\":\"%s\",\"region\":\"%s\",\"aadhaar\":\"%s\",\"votedCandidate\":\"%s\",\"hasVoted\":%b}",
                r.id, escapeJson(r.name), escapeJson(r.region), escapeJson(r.aadhaar), escapeJson(r.votedCandidate), r.hasVoted));
            if (i < list.size() - 1) sb.append(",");
        }
        sb.append("]");
        return sb.toString();
    }

    static String candidateListToJson(List<CandidateVote> list) {
        StringBuilder sb = new StringBuilder("[");
        for (int i = 0; i < list.size(); i++) {
            CandidateVote cv = list.get(i);
            sb.append(String.format("{\"name\":\"%s\",\"votes\":%d}", escapeJson(cv.name), cv.votes));
            if (i < list.size() - 1) sb.append(",");
        }
        sb.append("]");
        return sb.toString();
    }

    static String bstNodeToJson(BSTNode node) {
        if (node == null) return "null";
        return String.format("{\"id\":%d,\"name\":\"%s\",\"region\":\"%s\",\"aadhaar\":\"%s\",\"hasVoted\":%b,\"votedCandidate\":\"%s\",\"left\":%s,\"right\":%s}",
            node.record.id, escapeJson(node.record.name), escapeJson(node.record.region), escapeJson(node.record.aadhaar),
            node.record.hasVoted, escapeJson(node.record.votedCandidate),
            bstNodeToJson(node.left), bstNodeToJson(node.right));
    }

    static String avlNodeToJson(AVLNode node) {
        if (node == null) return "null";
        return String.format("{\"name\":\"%s\",\"votes\":%d,\"height\":%d,\"left\":%s,\"right\":%s}",
            escapeJson(node.data.name), node.data.votes, node.height,
            avlNodeToJson(node.left), avlNodeToJson(node.right));
    }

    static String btreeNodeToJson(BTreeNode node) {
        if (node == null) return "null";
        StringBuilder sb = new StringBuilder("{");
        sb.append("\"n\":").append(node.n).append(",");
        sb.append("\"leaf\":").append(node.leaf).append(",");
        sb.append("\"keys\":[");
        for (int i = 0; i < node.n; i++) {
            sb.append(node.keys[i]);
            if (i < node.n - 1) sb.append(",");
        }
        sb.append("],\"children\":[");
        if (!node.leaf) {
            for (int i = 0; i <= node.n; i++) {
                sb.append(btreeNodeToJson(node.children[i]));
                if (i < node.n) sb.append(",");
            }
        }
        sb.append("]}");
        return sb.toString();
    }

    static String graphToJson(Graph g) {
        StringBuilder sb = new StringBuilder("{");
        sb.append("\"nodes\":[");
        for (int i = 0; i < g.nodes.size(); i++) {
            sb.append("\"").append(escapeJson(g.nodes.get(i))).append("\"");
            if (i < g.nodes.size() - 1) sb.append(",");
        }
        sb.append("],\"edges\":[");
        List<Edge> edges = new ArrayList<>();
        for (String u : g.adjList.keySet()) {
            for (Edge e : g.adjList.get(u)) {
                if (e.src.compareTo(e.dest) < 0) edges.add(e);
            }
        }
        for (int i = 0; i < edges.size(); i++) {
            Edge e = edges.get(i);
            sb.append(String.format("{\"src\":\"%s\",\"dest\":\"%s\",\"weight\":%d}",
                escapeJson(e.src), escapeJson(e.dest), e.weight));
            if (i < edges.size() - 1) sb.append(",");
        }
        sb.append("]}");
        return sb.toString();
    }

    // Static Server & API endpoints
    static class StaticFileHandler implements HttpHandler {
        @Override
        public void handle(HttpExchange exchange) throws IOException {
            String path = exchange.getRequestURI().getPath();
            if (path.equals("/")) {
                path = "/index.html";
            }
            File file = new File("." + path);
            if (file.exists() && !file.isDirectory()) {
                byte[] bytes = Files.readAllBytes(file.toPath());
                String mime = "text/plain";
                if (path.endsWith(".html")) mime = "text/html";
                else if (path.endsWith(".css")) mime = "text/css";
                else if (path.endsWith(".js")) mime = "application/javascript";
                exchange.getResponseHeaders().set("Content-Type", mime);
                
                if ("HEAD".equalsIgnoreCase(exchange.getRequestMethod())) {
                    exchange.sendResponseHeaders(200, -1);
                } else {
                    exchange.sendResponseHeaders(200, bytes.length);
                    OutputStream os = exchange.getResponseBody();
                    os.write(bytes);
                    os.close();
                }
            } else {
                String res = "404 Not Found";
                if ("HEAD".equalsIgnoreCase(exchange.getRequestMethod())) {
                    exchange.sendResponseHeaders(404, -1);
                } else {
                    exchange.sendResponseHeaders(404, res.length());
                    OutputStream os = exchange.getResponseBody();
                    os.write(res.getBytes());
                    os.close();
                }
            }
        }
    }

    static void sendResponse(HttpExchange exchange, int code, String response, String contentType) throws IOException {
        exchange.getResponseHeaders().set("Access-Control-Allow-Origin", "*");
        exchange.getResponseHeaders().set("Access-Control-Allow-Methods", "GET, POST, DELETE, OPTIONS");
        exchange.getResponseHeaders().set("Access-Control-Allow-Headers", "Content-Type");
        exchange.getResponseHeaders().set("Content-Type", contentType);
        byte[] bytes = response.getBytes("UTF-8");
        exchange.sendResponseHeaders(code, bytes.length);
        OutputStream os = exchange.getResponseBody();
        os.write(bytes);
        os.close();
    }

    static String getRequestBody(HttpExchange exchange) throws IOException {
        InputStream is = exchange.getRequestBody();
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        byte[] buffer = new byte[1024];
        int len;
        while ((len = is.read(buffer)) != -1) bos.write(buffer, 0, len);
        return bos.toString("UTF-8");
    }

    static Map<String, String> parseJsonBody(String body) {
        Map<String, String> map = new HashMap<>();
        body = body.trim();
        if (body.startsWith("{") && body.endsWith("}")) {
            body = body.substring(1, body.length() - 1);
        }
        String[] pairs = body.split(",");
        for (String pair : pairs) {
            String[] kv = pair.split(":");
            if (kv.length >= 2) {
                String key = kv[0].trim().replace("\"", "");
                StringBuilder valBuilder = new StringBuilder();
                for (int i = 1; i < kv.length; i++) {
                    valBuilder.append(kv[i]);
                    if (i < kv.length - 1) valBuilder.append(":");
                }
                String val = valBuilder.toString().trim().replace("\"", "");
                map.put(key, val);
            }
        }
        return map;
    }

    static String getQueryParam(String query, String name) {
        if (query == null) return null;
        String[] pairs = query.split("&");
        for (String pair : pairs) {
            String[] kv = pair.split("=");
            if (kv.length == 2 && kv[0].trim().equals(name)) return kv[1].trim();
        }
        return null;
    }

    static class ApiHandler implements HttpHandler {
        @Override
        public void handle(HttpExchange exchange) throws IOException {
            String method = exchange.getRequestMethod();
            String path = exchange.getRequestURI().getPath();
            String query = exchange.getRequestURI().getQuery();
            
            if ("OPTIONS".equalsIgnoreCase(method)) {
                exchange.getResponseHeaders().set("Access-Control-Allow-Origin", "*");
                exchange.getResponseHeaders().set("Access-Control-Allow-Methods", "GET, POST, DELETE, OPTIONS");
                exchange.getResponseHeaders().set("Access-Control-Allow-Headers", "Content-Type");
                exchange.sendResponseHeaders(204, -1);
                return;
            }

            try {
                if (path.startsWith("/api/voters/search")) {
                    int sid = Integer.parseInt(getQueryParam(query, "id"));
                    bstCompareCount = 0;
                    VoterRecord found = bstSearch(voterBST, sid);
                    if (found != null) {
                        sendResponse(exchange, 200, String.format("{\"found\":true,\"record\":{\"id\":%d,\"name\":\"%s\",\"region\":\"%s\",\"aadhaar\":\"%s\",\"votedCandidate\":\"%s\",\"hasVoted\":%b},\"comparisons\":%d}",
                            found.id, escapeJson(found.name), escapeJson(found.region), escapeJson(found.aadhaar), escapeJson(found.votedCandidate), found.hasVoted, bstCompareCount), "application/json");
                    } else {
                        sendResponse(exchange, 200, "{\"found\":false,\"comparisons\":" + bstCompareCount + "}", "application/json");
                    }
                } else if (path.startsWith("/api/voters/report")) {
                    List<VoterRecord> in = new ArrayList<>(); bstInorder(voterBST, in);
                    List<VoterRecord> pre = new ArrayList<>(); bstPreorder(voterBST, pre);
                    List<VoterRecord> post = new ArrayList<>(); bstPostorder(voterBST, post);
                    List<VoterRecord> lvl = new ArrayList<>(); bstLevelOrder(voterBST, lvl);
                    sendResponse(exchange, 200, String.format("{\"inorder\":%s,\"preorder\":%s,\"postorder\":%s,\"levelorder\":%s}",
                        voterListToJson(in), voterListToJson(pre), voterListToJson(post), voterListToJson(lvl)), "application/json");
                } else if (path.startsWith("/api/voters")) {
                    if ("GET".equals(method)) {
                        sendResponse(exchange, 200, String.format("{\"voters\":%s,\"tree\":%s}", voterListToJson(voterList), bstNodeToJson(voterBST)), "application/json");
                    } else if ("POST".equals(method)) {
                        Map<String, String> body = parseJsonBody(getRequestBody(exchange));
                        int id = Integer.parseInt(body.get("id"));
                        
                        // Fraud Check 1: Duplicate Voter ID
                        if (bstSearch(voterBST, id) != null) {
                            sendResponse(exchange, 400, "{\"error\":\"Voter ID already registered\"}", "application/json");
                            return;
                        }
                        
                        String name = body.get("name");
                        String region = body.get("region");
                        String aadhaar = body.getOrDefault("aadhaar", "").trim();
                        
                        // Fraud Check 2: Aadhaar Format Validation
                        if (!aadhaar.isEmpty() && !aadhaar.matches("\\d{12}")) {
                            sendResponse(exchange, 400, "{\"error\":\"Aadhaar number must be exactly 12 digits\"}", "application/json");
                            return;
                        }
                        
                        // Fraud Check 3: Duplicate Aadhaar Detection
                        if (!aadhaar.isEmpty() && isAadhaarRegistered(aadhaar)) {
                            sendResponse(exchange, 400, "{\"error\":\"Aadhaar number already registered to another voter\"}", "application/json");
                            return;
                        }
                        
                        VoterRecord vr = new VoterRecord(id, name, region, aadhaar);
                        voterBST = bstInsert(voterBST, vr);
                        voterBTree.insert(id);
                        voterBPlusTree.insert(id, name);
                        voterList.add(vr);
                        DatabaseManager.insertVoter(vr);  // persist to PostgreSQL
                        sendResponse(exchange, 200, "{\"success\":true}", "application/json");
                    } else if ("DELETE".equals(method)) {
                        int id = Integer.parseInt(getQueryParam(query, "id"));
                        voterBST = bstDelete(voterBST, id);
                        voterList.removeIf(v -> v.id == id);
                        DatabaseManager.deleteVoter(id);  // remove from PostgreSQL
                        sendResponse(exchange, 200, "{\"success\":true}", "application/json");
                    }
                } else if (path.startsWith("/api/candidates")) {
                    if ("GET".equals(method)) {
                        sendResponse(exchange, 200, String.format("{\"candidates\":%s,\"tree\":%s}", candidateListToJson(candidateList), avlNodeToJson(candidateAVL)), "application/json");
                    } else if ("POST".equals(method)) {
                        Map<String, String> body = parseJsonBody(getRequestBody(exchange));
                        String name = body.get("name");
                        int votes = Integer.parseInt(body.get("votes"));
                        CandidateVote cv = avlSearch(candidateAVL, name);
                        if (cv == null) {
                            cv = new CandidateVote(name, votes);
                            candidateList.add(cv);
                        } else {
                            cv.votes = votes;
                        }
                        candidateAVL = avlInsert(candidateAVL, cv);
                        DatabaseManager.upsertCandidate(name, votes);  // persist to PostgreSQL
                        sendResponse(exchange, 200, "{\"success\":true}", "application/json");
                    } else if ("DELETE".equals(method)) {
                        String name = URLDecoder.decode(getQueryParam(query, "name"), "UTF-8");
                        candidateAVL = avlDelete(candidateAVL, name);
                        candidateList.removeIf(c -> c.name.equals(name));
                        DatabaseManager.deleteCandidate(name);  // remove from PostgreSQL
                        sendResponse(exchange, 200, "{\"success\":true}", "application/json");
                    }
                } else if (path.startsWith("/api/vote")) {
                    if ("POST".equals(method)) {
                        Map<String, String> body = parseJsonBody(getRequestBody(exchange));
                        int voterId = Integer.parseInt(body.get("voterId"));
                        String cName = body.get("candidateName");
                        VoterRecord voter = bstSearch(voterBST, voterId);
                        if (voter == null) {
                            sendResponse(exchange, 400, "{\"error\":\"Voter not registered\"}", "application/json");
                            return;
                        }
                        if (voter.hasVoted) {
                            sendResponse(exchange, 400, "{\"error\":\"Voter has already voted\"}", "application/json");
                            return;
                        }
                        CandidateVote cand = avlSearch(candidateAVL, cName);
                        if (cand == null) {
                            cand = new CandidateVote(cName, 1);
                            candidateList.add(cand);
                        } else {
                            cand.votes++;
                        }
                        candidateAVL = avlInsert(candidateAVL, cand);
                        voter.hasVoted = true;
                        voter.votedCandidate = cName;
                        DatabaseManager.castVote(voterId, cName);  // persist vote to PostgreSQL
                        sendResponse(exchange, 200, "{\"success\":true}", "application/json");
                    }
                } else if (path.startsWith("/api/benchmark/sort")) {
                    int[] sizes = {100, 1000, 5000};
                    StringBuilder sb = new StringBuilder("[");
                    for (int size : sizes) {
                        String[] types = {"Random", "Sorted", "Reverse"};
                        for (String type : types) {
                            int[] arr = generateArray(size, type);
                            
                            double bubbleTime = -1;
                            if (size <= 1000) {
                                int[] copy = Arrays.copyOf(arr, arr.length);
                                long start = System.nanoTime();
                                bubbleSortArray(copy);
                                bubbleTime = (System.nanoTime() - start) / 1e6;
                            }
                            
                            int[] cMerge = Arrays.copyOf(arr, arr.length);
                            long start = System.nanoTime();
                            mergeSortArray(cMerge, 0, cMerge.length - 1);
                            double mergeTime = (System.nanoTime() - start) / 1e6;
                            
                            int[] cQuick = Arrays.copyOf(arr, arr.length);
                            start = System.nanoTime();
                            quickSortArray(cQuick, 0, cQuick.length - 1);
                            double quickTime = (System.nanoTime() - start) / 1e6;
                            
                            int[] cHeap = Arrays.copyOf(arr, arr.length);
                            start = System.nanoTime();
                            heapSortArray(cHeap);
                            double heapTime = (System.nanoTime() - start) / 1e6;
                            
                            int[] cRadix = Arrays.copyOf(arr, arr.length);
                            start = System.nanoTime();
                            radixSortArray(cRadix);
                            double radixTime = (System.nanoTime() - start) / 1e6;
                            
                            sb.append(String.format("{\"size\":%d,\"type\":\"%s\",\"bubble\":%.3f,\"merge\":%.3f,\"quick\":%.3f,\"heap\":%.3f,\"radix\":%.3f}",
                                size, type, bubbleTime, mergeTime, quickTime, heapTime, radixTime));
                            if (!(size == 5000 && type.equals("Reverse"))) sb.append(",");
                        }
                    }
                    sb.append("]");
                    sendResponse(exchange, 200, sb.toString(), "application/json");
                } else if (path.startsWith("/api/benchmark/height")) {
                    BSTNode testBST = null;
                    AVLNode testAVL = null;
                    for (int i = 1; i <= 100; i++) {
                        testBST = bstInsert(testBST, new VoterRecord(i, "V", ""));
                        testAVL = avlInsert(testAVL, new CandidateVote("C" + i, i));
                    }
                    sendResponse(exchange, 200, String.format("{\"bstHeight\":%d,\"avlHeight\":%d}", getBSTHeight(testBST), getAVLHeight(testAVL)), "application/json");
                } else if (path.startsWith("/api/indexing/btree")) {
                    sendResponse(exchange, 200, String.format("{\"tree\":%s}", btreeNodeToJson(voterBTree.root)), "application/json");
                } else if (path.startsWith("/api/indexing/bplus")) {
                    int min = Integer.parseInt(getQueryParam(query, "min"));
                    int max = Integer.parseInt(getQueryParam(query, "max"));
                    List<String> rangeRes = voterBPlusTree.rangeQuery(min, max);
                    StringBuilder sb = new StringBuilder("[");
                    for (int i = 0; i < rangeRes.size(); i++) {
                        sb.append("\"").append(escapeJson(rangeRes.get(i))).append("\"");
                        if (i < rangeRes.size() - 1) sb.append(",");
                    }
                    sb.append("]");
                    sendResponse(exchange, 200, String.format("{\"results\":%s}", sb.toString()), "application/json");
                } else if (path.startsWith("/api/indexing/segment")) {
                    if ("GET".equals(method)) {
                        int l = Integer.parseInt(getQueryParam(query, "l"));
                        int r = Integer.parseInt(getQueryParam(query, "r"));
                        int sum = segTree.queryRange(l, r);
                        sendResponse(exchange, 200, String.format("{\"sum\":%d,\"votes\":%s}", sum, Arrays.toString(regionalVotes)), "application/json");
                    } else if ("POST".equals(method)) {
                        Map<String, String> body = parseJsonBody(getRequestBody(exchange));
                        int l = Integer.parseInt(body.get("l"));
                        int r = Integer.parseInt(body.get("r"));
                        int val = Integer.parseInt(body.get("val"));
                        segTree.updateRange(l, r, val);
                        for (int i = l; i <= r; i++) regionalVotes[i] += val;
                        sendResponse(exchange, 200, String.format("{\"success\":true,\"votes\":%s}", Arrays.toString(regionalVotes)), "application/json");
                    }
                } else if (path.startsWith("/api/indexing/fenwick")) {
                    if ("GET".equals(method)) {
                        int idx = Integer.parseInt(getQueryParam(query, "idx"));
                        int sum = fenwickTree.query(idx);
                        sendResponse(exchange, 200, String.format("{\"prefixSum\":%d,\"votes\":%s}", sum, Arrays.toString(regionalVotes)), "application/json");
                    } else if ("POST".equals(method)) {
                        Map<String, String> body = parseJsonBody(getRequestBody(exchange));
                        int idx = Integer.parseInt(body.get("idx"));
                        int delta = Integer.parseInt(body.get("delta"));
                        fenwickTree.update(idx, delta);
                        regionalVotes[idx - 1] += delta;
                        sendResponse(exchange, 200, String.format("{\"success\":true,\"votes\":%s}", Arrays.toString(regionalVotes)), "application/json");
                    }
                } else if (path.startsWith("/api/indexing/compare")) {
                    BSTNode t1 = null;
                    t1 = bstInsert(t1, new VoterRecord(10, "A", ""));
                    t1 = bstInsert(t1, new VoterRecord(5, "B", ""));
                    t1 = bstInsert(t1, new VoterRecord(15, "C", ""));
                    BSTNode t2 = null;
                    t2 = bstInsert(t2, new VoterRecord(10, "A", ""));
                    t2 = bstInsert(t2, new VoterRecord(5, "B", ""));
                    t2 = bstInsert(t2, new VoterRecord(15, "C", ""));
                    BSTNode t3 = null;
                    t3 = bstInsert(t3, new VoterRecord(20, "X", ""));
                    t3 = bstInsert(t3, new VoterRecord(15, "Y", ""));
                    t3 = bstInsert(t3, new VoterRecord(25, "Z", ""));
                    
                    sendResponse(exchange, 200, String.format("{\"identical\":%b,\"isomorphic\":%b}",
                        areBSTIdentical(t1, t2), areBSTIsomorphic(t1, t3)), "application/json");
                } else if (path.startsWith("/api/network/mst")) {
                    List<Edge> kMst = kruskalMST(networkGraph);
                    List<Edge> pMst = primMST(networkGraph);
                    int kCost = 0, pCost = 0;
                    StringBuilder kSb = new StringBuilder("[");
                    for (int i = 0; i < kMst.size(); i++) {
                        Edge e = kMst.get(i); kCost += e.weight;
                        kSb.append(String.format("{\"src\":\"%s\",\"dest\":\"%s\",\"weight\":%d}", e.src, e.dest, e.weight));
                        if (i < kMst.size() - 1) kSb.append(",");
                    }
                    kSb.append("]");
                    StringBuilder pSb = new StringBuilder("[");
                    for (int i = 0; i < pMst.size(); i++) {
                        Edge e = pMst.get(i); pCost += e.weight;
                        pSb.append(String.format("{\"src\":\"%s\",\"dest\":\"%s\",\"weight\":%d}", e.src, e.dest, e.weight));
                        if (i < pMst.size() - 1) pSb.append(",");
                    }
                    pSb.append("]");
                    sendResponse(exchange, 200, String.format("{\"kruskal\":%s,\"kruskalCost\":%d,\"prim\":%s,\"primCost\":%d}",
                        kSb.toString(), kCost, pSb.toString(), pCost), "application/json");
                } else if (path.startsWith("/api/network/paths")) {
                    String src = getQueryParam(query, "src");
                    if (src == null) src = "HQ";
                    Map<String, Integer> dists = dijkstra(networkGraph, src);
                    
                    // Bellman-Ford
                    Graph bfGraph = new Graph();
                    bfGraph.addEdge("HQ", "Hub_A", 10);
                    bfGraph.addEdge("Hub_A", "Hub_B", -3);
                    bfGraph.addEdge("Hub_B", "Station_1", 2);
                    bfGraph.addEdge("HQ", "Station_1", 15);
                    bfGraph.buildMatrix();
                    boolean[] hasNegCycle = new boolean[1];
                    Map<String, Integer> bfDists = bellmanFord(bfGraph, "HQ", hasNegCycle);

                    // Floyd-Warshall
                    int[][] fw = floydWarshall(networkGraph);
                    
                    StringBuilder dSb = new StringBuilder("{");
                    int idx = 0;
                    for (String key : dists.keySet()) {
                        dSb.append(String.format("\"%s\":%s", key, dists.get(key) == Integer.MAX_VALUE ? "null" : dists.get(key)));
                        if (idx < dists.size() - 1) dSb.append(",");
                        idx++;
                    }
                    dSb.append("}");

                    StringBuilder bfSb = new StringBuilder("{");
                    idx = 0;
                    for (String key : bfDists.keySet()) {
                        bfSb.append(String.format("\"%s\":%s", key, bfDists.get(key) == 1000000 ? "null" : bfDists.get(key)));
                        if (idx < bfDists.size() - 1) bfSb.append(",");
                        idx++;
                    }
                    bfSb.append("}");

                    StringBuilder fwSb = new StringBuilder("[");
                    for (int i = 0; i < fw.length; i++) {
                        fwSb.append("[");
                        for (int j = 0; j < fw[i].length; j++) {
                            fwSb.append(fw[i][j] == 1000000 ? "null" : fw[i][j]);
                            if (j < fw[i].length - 1) fwSb.append(",");
                        }
                        fwSb.append("]");
                        if (i < fw.length - 1) fwSb.append(",");
                    }
                    fwSb.append("]");

                    StringBuilder nSb = new StringBuilder("[");
                    for (int i = 0; i < networkGraph.nodes.size(); i++) {
                        nSb.append("\"").append(escapeJson(networkGraph.nodes.get(i))).append("\"");
                        if (i < networkGraph.nodes.size() - 1) nSb.append(",");
                    }
                    nSb.append("]");

                    sendResponse(exchange, 200, String.format("{\"dijkstra\":%s,\"bellmanFord\":%s,\"bellmanFordNegativeCycle\":%b,\"floydWarshall\":%s,\"nodes\":%s}",
                        dSb.toString(), bfSb.toString(), hasNegCycle[0], fwSb.toString(), nSb.toString()), "application/json");
                } else if (path.startsWith("/api/network/scheduling")) {
                    List<int[]> edges = new ArrayList<>();
                    edges.add(new int[]{0, 1});
                    edges.add(new int[]{1, 2});
                    edges.add(new int[]{2, 3});
                    edges.add(new int[]{3, 4});
                    edges.add(new int[]{4, 5});
                    edges.add(new int[]{4, 6});
                    edges.add(new int[]{5, 6});
                    List<Integer> order = topologicalSort(7, edges);
                    sendResponse(exchange, 200, String.format("{\"order\":%s}", order.toString()), "application/json");
                } else if (path.startsWith("/api/network/edge")) {
                    if ("POST".equals(method)) {
                        Map<String, String> body = parseJsonBody(getRequestBody(exchange));
                        String src = body.get("src");
                        String dest = body.get("dest");
                        int weight = Integer.parseInt(body.get("weight"));
                        networkGraph.removeEdge(src, dest);
                        networkGraph.addEdge(src, dest, weight);
                        networkGraph.buildMatrix();
                        sendResponse(exchange, 200, "{\"success\":true}", "application/json");
                    } else if ("DELETE".equals(method)) {
                        String src = getQueryParam(query, "src");
                        String dest = getQueryParam(query, "dest");
                        networkGraph.removeEdge(src, dest);
                        networkGraph.buildMatrix();
                        sendResponse(exchange, 200, "{\"success\":true}", "application/json");
                    }
                } else if (path.startsWith("/api/network/node")) {
                    if ("POST".equals(method)) {
                        Map<String, String> body = parseJsonBody(getRequestBody(exchange));
                        String name = body.get("name");
                        networkGraph.addNode(name);
                        networkGraph.buildMatrix();
                        sendResponse(exchange, 200, "{\"success\":true}", "application/json");
                    } else if ("DELETE".equals(method)) {
                        String name = getQueryParam(query, "name");
                        networkGraph.removeNode(name);
                        networkGraph.buildMatrix();
                        sendResponse(exchange, 200, "{\"success\":true}", "application/json");
                    }
                } else if (path.startsWith("/api/network/reset")) {
                    if ("POST".equals(method)) {
                        networkGraph = new Graph();
                        networkGraph.addEdge("HQ",        "North_Hub",  10);
                        networkGraph.addEdge("HQ",        "South_Hub",  15);
                        networkGraph.addEdge("North_Hub", "Station_1",  12);
                        networkGraph.addEdge("South_Hub", "Station_2",   8);
                        networkGraph.addEdge("Station_1", "Station_3",   5);
                        networkGraph.addEdge("Station_2", "Station_3",  14);
                        networkGraph.buildMatrix();
                        
                        // Also reset database to default sample data and reload
                        DatabaseManager.clearAll();
                        loadSampleData();
                        
                        sendResponse(exchange, 200, "{\"success\":true}", "application/json");
                    }
                } else if (path.startsWith("/api/network/clear")) {
                    if ("POST".equals(method)) {
                        networkGraph = new Graph();
                        networkGraph.buildMatrix();
                        sendResponse(exchange, 200, "{\"success\":true}", "application/json");
                    }
                } else if (path.startsWith("/api/network/sccs")) {
                    int V = networkGraph.nodes.size();
                    DirectedGraph dg = new DirectedGraph(V);
                    for (String u : networkGraph.adjList.keySet()) {
                        int uIdx = networkGraph.getIndex(u);
                        for (Edge e : networkGraph.adjList.get(u)) {
                            int vIdx = networkGraph.getIndex(e.dest);
                            dg.addEdge(uIdx, vIdx);
                        }
                    }
                    List<List<Integer>> sccs = dg.getSCCs();
                    StringBuilder sb = new StringBuilder("[");
                    for (int i = 0; i < sccs.size(); i++) {
                        List<Integer> comp = sccs.get(i);
                        sb.append("[");
                        for (int j = 0; j < comp.size(); j++) {
                            String name = networkGraph.nodes.get(comp.get(j));
                            sb.append("\"").append(escapeJson(name)).append("\"");
                            if (j < comp.size() - 1) sb.append(",");
                        }
                        sb.append("]");
                        if (i < sccs.size() - 1) sb.append(",");
                    }
                    sb.append("]");
                    sendResponse(exchange, 200, String.format("{\"sccs\":%s}", sb.toString()), "application/json");
                } else if (path.startsWith("/api/network")) {
                    String src = getQueryParam(query, "src");
                    if (src == null) src = "HQ";
                    boolean cycle = dfsCycle(networkGraph, src, null, new HashSet<>());
                    int compCount = countConnectedComponents(networkGraph);
                    sendResponse(exchange, 200, String.format("{\"graph\":%s,\"bfs\":%s,\"cycle\":%b,\"components\":%d}",
                        graphToJson(networkGraph), stringListToJson(bfs(networkGraph, src)), cycle, compCount), "application/json");
                } else if (path.startsWith("/api/optimize/activity")) {
                    List<Activity> acts = new ArrayList<>();
                    acts.add(new Activity("Worker Training A", 9, 11));
                    acts.add(new Activity("Worker Training B", 10, 12));
                    acts.add(new Activity("Worker Training C", 11, 13));
                    acts.add(new Activity("Worker Training D", 12, 14));
                    acts.add(new Activity("Worker Training E", 13, 15));
                    List<Activity> selected = activitySelection(acts);
                    StringBuilder sb = new StringBuilder("[");
                    for (int i = 0; i < selected.size(); i++) {
                        Activity a = selected.get(i);
                        sb.append(String.format("{\"name\":\"%s\",\"start\":%d,\"end\":%d}", escapeJson(a.name), a.start, a.end));
                        if (i < selected.size() - 1) sb.append(",");
                    }
                    sb.append("]");
                    sendResponse(exchange, 200, String.format("{\"activities\":%s}", sb.toString()), "application/json");
                } else if (path.startsWith("/api/optimize/knapsack")) {
                    double cap = Double.parseDouble(getQueryParam(query, "cap"));
                    List<KnapsackItem> items = new ArrayList<>();
                    items.add(new KnapsackItem("Leaflet Campaign", 100, 20));
                    items.add(new KnapsackItem("Digital Advertising", 300, 30));
                    items.add(new KnapsackItem("Townhall Events", 180, 40));
                    List<String> alloc = new ArrayList<>();
                    double fracVal = fractionalKnapsack(items, cap, alloc);
                    
                    int[] w = {10, 20, 30};
                    int[] v = {60, 100, 120};
                    int zeroOneVal = knapsack01(w, v, (int)cap);

                    StringBuilder sb = new StringBuilder("[");
                    for (int i = 0; i < alloc.size(); i++) {
                        sb.append("\"").append(escapeJson(alloc.get(i))).append("\"");
                        if (i < alloc.size() - 1) sb.append(",");
                    }
                    sb.append("]");

                    sendResponse(exchange, 200, String.format("{\"fractionalValue\":%.2f,\"fractionalAllocation\":%s,\"zeroOneValue\":%d}",
                        fracVal, sb.toString(), zeroOneVal), "application/json");
                } else if (path.startsWith("/api/optimize/huffman")) {
                    Map<String, String> body = parseJsonBody(getRequestBody(exchange));
                    String text = body.get("text");
                    if (text == null || text.isEmpty()) {
                        sendResponse(exchange, 400, "{\"error\":\"Empty text\"}", "application/json");
                        return;
                    }
                    Map<Character, Integer> freqs = new HashMap<>();
                    for (char c : text.toCharArray()) freqs.put(c, freqs.getOrDefault(c, 0) + 1);
                    HuffmanNode rootNode = buildHuffmanTree(freqs);
                    Map<Character, String> codes = new HashMap<>();
                    buildHuffmanCodes(rootNode, "", codes);
                    String enc = huffmanEncode(text, codes);
                    String dec = huffmanDecode(rootNode, enc);

                    StringBuilder cSb = new StringBuilder("{");
                    int idx = 0;
                    for (char c : codes.keySet()) {
                        cSb.append(String.format("\"%s\":\"%s\"", String.valueOf(c), codes.get(c)));
                        if (idx < codes.size() - 1) cSb.append(",");
                        idx++;
                    }
                    cSb.append("}");

                    sendResponse(exchange, 200, String.format("{\"codes\":%s,\"originalBits\":%d,\"compressedBits\":%d,\"encoded\":\"%s\",\"decoded\":\"%s\"}",
                        cSb.toString(), text.length() * 8, enc.length(), enc, escapeJson(dec)), "application/json");
                } else if (path.startsWith("/api/optimize/dp")) {
                    String s1 = getQueryParam(query, "s1");
                    String s2 = getQueryParam(query, "s2");
                    int amount = Integer.parseInt(getQueryParam(query, "amount"));
                    
                    int lcsLen = lcs(s1, s2);
                    int editDist = editDistance(s1, s2);
                    
                    int[] turnout = {10, 22, 9, 33, 21, 50, 41, 60};
                    int lisLen = lis(turnout);
                    
                    int[] dims = {10, 20, 30, 40};
                    int mcmVal = mcm(dims);

                    // Coin Change Greedy vs DP
                    int[] coins = {4, 3, 1};
                    List<Integer> grRes = coinChangeGreedy(coins, amount);
                    List<Integer> dpRes = new ArrayList<>();
                    coinChangeTabulation(new int[]{1, 3, 4}, amount, dpRes);

                    sendResponse(exchange, 200, String.format("{\"lcs\":%d,\"editDistance\":%d,\"lis\":%d,\"mcm\":%d,\"greedyCoinChange\":%s,\"dpCoinChange\":%s}",
                        lcsLen, editDist, lisLen, mcmVal, (grRes == null ? "null" : grRes.toString()), dpRes.toString()), "application/json");
                } else {
                    sendResponse(exchange, 404, "{\"error\":\"Not Found\"}", "application/json");
                }
            } catch (Exception e) {
                sendResponse(exchange, 400, "{\"error\":\"" + escapeJson(e.getMessage()) + "\"}", "application/json");
            }
        }
    }

    public static void main(String[] args) {
        // Initialise PostgreSQL connection first
        DatabaseManager.init();
        loadSampleData();

        // Start Web Server Thread
        new Thread(() -> {
            try {
                HttpServer server = HttpServer.create(new InetSocketAddress(8080), 0);
                server.createContext("/", new StaticFileHandler());
                server.createContext("/api", new ApiHandler());
                server.setExecutor(java.util.concurrent.Executors.newFixedThreadPool(4));
                server.start();
                System.out.println();
                System.out.println("  +---------------------------------------------------+");
                System.out.println("  |  [OK] Server  ->  http://localhost:8080           |");
                System.out.println("  |  [OK] Database ->  securevote (PostgreSQL)        |");
                System.out.println("  +---------------------------------------------------+");
            } catch (Exception e) {
                System.err.println("Failed to start web server: " + e.getMessage());
            }
        }).start();

        // CLI Menu Loop
        Scanner sc = new Scanner(System.in);
        while (true) {
            System.out.println();
            System.out.println("  +---------------------------------------------------+");
            System.out.println("  |         SecureVote  -  Election Analytics         |");
            System.out.println("  |         http://localhost:8080                     |");
            System.out.println("  +---------------------------------------------------+");
            System.out.println("  |  Menu Options                                     |");
            System.out.println("  +---------------------------------------------------+");
            System.out.println("  |  1  ->  Register and Search Voters                |");
            System.out.println("  |  2  ->  Cast Votes and View Standings             |");
            System.out.println("  |  3  ->  View Votes by Region and ID               |");
            System.out.println("  |  4  ->  Check Voting Center Connections           |");
            System.out.println("  |  5  ->  Find Delivery Routes and Schedules        |");
            System.out.println("  +---------------------------------------------------+");
            System.out.println("  |  6  ->  Reset to Default Sample Data              |");
            System.out.println("  |  7  ->  Exit Program                              |");
            System.out.println("  +---------------------------------------------------+");
            System.out.print("  Select (1-7): ");

            int choice = -1;
            try {
                choice = sc.nextInt(); sc.nextLine();
            } catch (Exception e) {
                System.out.println("  [!] Invalid input - please enter a number between 1 and 7.");
                sc.nextLine();
                continue;
            }

            if (choice == 7) {
                System.out.println();
                System.out.println("  +---------------------------------------------------+");
                System.out.println("  |  SecureVote shutdown. Goodbye!                    |");
                System.out.println("  +---------------------------------------------------+");
                System.exit(0);
            }

            switch (choice) {
                case 1:
                    handleVoterRegistration(sc);
                    break;
                case 2:
                    handleCandidateDatabase(sc);
                    break;
                case 3:
                    handleIndexingRangeQueries(sc);
                    break;
                case 4:
                    handleElectionNetwork(sc);
                    break;
                case 5:
                    handleRoutesScheduling(sc);
                    break;
                case 6:
                    loadSampleData();
                    break;
                default:
                    System.out.println("  [!] Invalid choice. Enter a number from 1 to 7.");
            }
        }
    }

    // ==========================================
    // MODULE HANDLERS FOR CLI
    // ==========================================

    private static void handleVoterRegistration(Scanner sc) {
        while (true) {
            System.out.println("\n--- VOTER REGISTRATION & SEARCH ---");
            System.out.println("1. Add a New Voter");
            System.out.println("2. Find a Voter by ID Number");
            System.out.println("3. Remove a Registered Voter");
            System.out.println("4. Show List of All Voters");
            System.out.println("5. Back to Main Menu");
            System.out.print("Select action (1-5): ");
            int option = sc.nextInt(); sc.nextLine();
            if (option == 5) break;
            switch (option) {
                case 1:
                    System.out.print("Enter Voter ID: ");
                    int id = sc.nextInt(); sc.nextLine();
                    
                    // Fraud Check 1: Duplicate Voter ID
                    if (bstSearch(voterBST, id) != null) {
                        System.out.println("\n[FRAUD ALERT] Registration Rejected: Voter ID " + id + " is already registered!");
                        break;
                    }
                    
                    System.out.print("Enter Voter Name: ");
                    String name = sc.nextLine();
                    System.out.print("Enter Voter Region: ");
                    String region = sc.nextLine();
                    System.out.print("Enter Voter Aadhaar Number: ");
                    String aadhaar = sc.nextLine().trim();
                    
                    // Fraud Check 2: Aadhaar Format Validation (12 digits)
                    if (!aadhaar.isEmpty() && !aadhaar.matches("\\d{12}")) {
                        System.out.println("\n[FRAUD ALERT] Registration Rejected: Aadhaar number must be exactly 12 digits!");
                        break;
                    }
                    
                    // Fraud Check 3: Duplicate Aadhaar Detection
                    if (!aadhaar.isEmpty() && isAadhaarRegistered(aadhaar)) {
                        System.out.println("\n[FRAUD ALERT] Registration Rejected: Aadhaar number " + aadhaar + " is already registered to another voter!");
                        break;
                    }
                    
                    VoterRecord vr = new VoterRecord(id, name, region, aadhaar);
                    voterBST = bstInsert(voterBST, vr);
                    voterBTree.insert(id);
                    voterBPlusTree.insert(id, name);
                    voterList.add(vr);
                    DatabaseManager.insertVoter(vr);
                    System.out.println("[OK] Registered successfully.");
                    break;
                case 2:
                    System.out.print("Enter Search Voter ID: ");
                    int sid = sc.nextInt(); sc.nextLine();
                    bstCompareCount = 0;
                    VoterRecord found = bstSearch(voterBST, sid);
                    if (found != null) {
                        System.out.println("Found: " + found);
                    } else {
                        System.out.println("Voter not found.");
                    }
                    System.out.println("[Search Speed Info] Number of checks made to find voter: " + bstCompareCount);
                    break;
                case 3:
                    System.out.print("Enter Voter ID to de-register: ");
                    int did = sc.nextInt(); sc.nextLine();
                    voterBST = bstDelete(voterBST, did);
                    voterList.removeIf(v -> v.id == did);
                    DatabaseManager.deleteVoter(did);
                    System.out.println("[OK] Voter removed from BST.");
                    break;
                case 4:
                    System.out.println("\nTree traversals represent different database audit orderings:");
                    List<VoterRecord> in = new ArrayList<>(); bstInorder(voterBST, in);
                    List<VoterRecord> pre = new ArrayList<>(); bstPreorder(voterBST, pre);
                    List<VoterRecord> post = new ArrayList<>(); bstPostorder(voterBST, post);
                    List<VoterRecord> level = new ArrayList<>(); bstLevelOrder(voterBST, level);
                    
                    System.out.println("INORDER (Sorted ID order):");
                    for (VoterRecord r : in) System.out.println("  " + r);
                    System.out.println("PREORDER (Root first):");
                    for (VoterRecord r : pre) System.out.println("  " + r);
                    System.out.println("POSTORDER (Children first):");
                    for (VoterRecord r : post) System.out.println("  " + r);
                    System.out.println("LEVEL-ORDER (BFS order):");
                    for (VoterRecord r : level) System.out.println("  " + r);
                    break;
                default:
                    System.out.println("Invalid selection.");
            }
        }
    }

    private static void handleCandidateDatabase(Scanner sc) {
        while (true) {
            System.out.println("\n--- CANDIDATES & VOTING ---");
            System.out.println("1. View Live Candidate Standings");
            System.out.println("2. Add or Update Candidate");
            System.out.println("3. Remove / Disqualify Candidate");
            System.out.println("4. Cast a Vote for a Candidate");
            System.out.println("5. Compare Database Organizing Speeds");
            System.out.println("6. Back to Main Menu");
            System.out.print("Select action (1-6): ");
            int option = sc.nextInt(); sc.nextLine();
            if (option == 6) break;
            switch (option) {
                case 1:
                    List<CandidateVote> list = new ArrayList<>();
                    avlInorder(candidateAVL, list);
                    System.out.println("\n--- Current Candidates (Inorder) ---");
                    for (CandidateVote cv : list) System.out.println("  " + cv);
                    break;
                case 2:
                    System.out.print("Enter Candidate Name: ");
                    String name = sc.nextLine();
                    System.out.print("Enter Starting Votes: ");
                    int votes = sc.nextInt(); sc.nextLine();
                    CandidateVote cv = avlSearch(candidateAVL, name);
                    if (cv == null) {
                        cv = new CandidateVote(name, votes);
                        candidateList.add(cv);
                    } else {
                        cv.votes = votes;
                    }
                    candidateAVL = avlInsert(candidateAVL, cv);
                    DatabaseManager.upsertCandidate(name, votes);
                    System.out.println("[OK] Candidate AVL tree updated & balanced.");
                    break;
                case 3:
                    System.out.print("Enter Candidate Name to remove: ");
                    String rname = sc.nextLine();
                    candidateAVL = avlDelete(candidateAVL, rname);
                    candidateList.removeIf(c -> c.name.equals(rname));
                    DatabaseManager.deleteCandidate(rname);
                    System.out.println("[OK] Candidate removed and AVL tree rebalanced.");
                    break;
                case 4:
                    System.out.print("Enter Voter ID: ");
                    int vid = sc.nextInt(); sc.nextLine();
                    VoterRecord voter = bstSearch(voterBST, vid);
                    if (voter == null) {
                        System.out.println("Error: Voter not registered.");
                        break;
                    }
                    if (voter.hasVoted) {
                        System.out.println("Error: Voter ID " + vid + " has already cast a vote!");
                        break;
                    }
                    List<CandidateVote> candList = new ArrayList<>();
                    avlInorder(candidateAVL, candList);
                    String cName = "";
                    if (candList.isEmpty()) {
                        System.out.print("Enter Candidate Name: ");
                        cName = sc.nextLine().trim();
                    } else {
                        System.out.println("Available Candidates:");
                        for (int i = 0; i < candList.size(); i++) {
                            System.out.println("  " + (i + 1) + ". " + candList.get(i).name);
                        }
                        System.out.print("Select a candidate (1-" + candList.size() + ") or type a new candidate name: ");
                        String input = sc.nextLine().trim();
                        try {
                            int choice = Integer.parseInt(input);
                            if (choice >= 1 && choice <= candList.size()) {
                                cName = candList.get(choice - 1).name;
                            } else {
                                System.out.println("Invalid number. Using '" + input + "' as a new candidate name.");
                                cName = input;
                            }
                        } catch (NumberFormatException e) {
                            cName = input;
                        }
                    }
                    if (cName.isEmpty()) {
                        System.out.println("Error: Candidate name cannot be empty.");
                        break;
                    }
                    CandidateVote cand = avlSearch(candidateAVL, cName);
                    if (cand == null) {
                        System.out.println("Candidate not registered. Adding candidate with 1 vote.");
                        cand = new CandidateVote(cName, 1);
                        candidateList.add(cand);
                    } else {
                        cand.votes++;
                    }
                    candidateAVL = avlInsert(candidateAVL, cand);
                    voter.hasVoted = true;
                    voter.votedCandidate = cName;
                    DatabaseManager.castVote(vid, cName);
                    System.out.println("[OK] Vote cast successfully.");
                    break;
                case 5:
                    System.out.println("\n--- Database Organizing Speed Comparison ---");
                    BSTNode testBST = null;
                    AVLNode testAVL = null;
                    for (int i = 1; i <= 100; i++) {
                        testBST = bstInsert(testBST, new VoterRecord(i, "Voter" + i, "Region"));
                        testAVL = avlInsert(testAVL, new CandidateVote("Cand" + i, i));
                    }
                    System.out.println("Slow Organizer Height: " + getBSTHeight(testBST) + " (Unbalanced - gets slower as data grows)");
                    System.out.println("Fast Organizer Height: " + getAVLHeight(testAVL) + " (Balanced - stays fast as data grows)");
                    break;
                default:
                    System.out.println("Invalid selection.");
            }
        }
    }

    private static void handleIndexingRangeQueries(Scanner sc) {
        while (true) {
            System.out.println("\n--- DETAILED REGIONAL VOTES & SEARCH TOOLS ---");
            System.out.println("1. View Voter ID Search Index");
            System.out.println("2. Search Voter IDs in a Range");
            System.out.println("3. View and Update Regional Votes (Lazy)");
            System.out.println("4. View and Update Regional Prefix Sums");
            System.out.println("5. Compare Search Tree Layouts");
            System.out.println("6. Back to Main Menu");
            System.out.print("Select action (1-6): ");
            int option = sc.nextInt(); sc.nextLine();
            if (option == 6) break;
            switch (option) {
                case 1:
                    voterBTree.printTree(voterBTree.root, 0);
                    break;
                case 2:
                    System.out.print("Enter Min ID: ");
                    int minId = sc.nextInt();
                    System.out.print("Enter Max ID: ");
                    int maxId = sc.nextInt(); sc.nextLine();
                    List<String> rangeRes = voterBPlusTree.rangeQuery(minId, maxId);
                    for (String str : rangeRes) System.out.println("  " + str);
                    break;
                case 3:
                    System.out.println("Current votes in 6 regions: " + Arrays.toString(regionalVotes));
                    System.out.println("1. Get total votes for a range of regions");
                    System.out.println("2. Add votes to a range of regions");
                    System.out.print("Choose: ");
                    int stOpt = sc.nextInt();
                    if (stOpt == 1) {
                        System.out.print("Enter start (0-5): ");
                        int l = sc.nextInt();
                        System.out.print("Enter end (0-5): ");
                        int r = sc.nextInt(); sc.nextLine();
                        System.out.println("Total: " + segTree.queryRange(l, r));
                    } else if (stOpt == 2) {
                        System.out.print("Enter start (0-5): ");
                        int l = sc.nextInt();
                        System.out.print("Enter end (0-5): ");
                        int r = sc.nextInt();
                        System.out.print("Enter increment: ");
                        int val = sc.nextInt(); sc.nextLine();
                        segTree.updateRange(l, r, val);
                        for (int i = l; i <= r; i++) regionalVotes[i] += val;
                        System.out.println("Updated: " + Arrays.toString(regionalVotes));
                    }
                    break;
                case 4:
                    System.out.println("Current: " + Arrays.toString(regionalVotes));
                    System.out.println("1. Get total votes from region 1 up to a limit");
                    System.out.println("2. Add votes to a single region");
                    System.out.print("Choose: ");
                    int ftOpt = sc.nextInt();
                    if (ftOpt == 1) {
                        System.out.print("Prefix limit: ");
                        int idx = sc.nextInt(); sc.nextLine();
                        System.out.println("Sum: " + fenwickTree.query(idx));
                    } else if (ftOpt == 2) {
                        System.out.print("Index (1-6): ");
                        int idx = sc.nextInt();
                        System.out.print("Delta: ");
                        int delta = sc.nextInt(); sc.nextLine();
                        fenwickTree.update(idx, delta);
                        regionalVotes[idx - 1] += delta;
                        System.out.println("Updated: " + Arrays.toString(regionalVotes));
                    }
                    break;
                case 5:
                    BSTNode t1 = null;
                    t1 = bstInsert(t1, new VoterRecord(10, "A", ""));
                    t1 = bstInsert(t1, new VoterRecord(5, "B", ""));
                    t1 = bstInsert(t1, new VoterRecord(15, "C", ""));
                    BSTNode t2 = null;
                    t2 = bstInsert(t2, new VoterRecord(10, "A", ""));
                    t2 = bstInsert(t2, new VoterRecord(5, "B", ""));
                    t2 = bstInsert(t2, new VoterRecord(15, "C", ""));
                    BSTNode t3 = null;
                    t3 = bstInsert(t3, new VoterRecord(20, "X", ""));
                    t3 = bstInsert(t3, new VoterRecord(15, "Y", ""));
                    t3 = bstInsert(t3, new VoterRecord(25, "Z", ""));
                    System.out.println("Are T1 and T2 identical? " + areBSTIdentical(t1, t2));
                    System.out.println("Are T1 and T3 isomorphic? " + areBSTIsomorphic(t1, t3));
                    break;
                default:
                    System.out.println("Invalid selection.");
            }
        }
    }

    private static void handleElectionNetwork(Scanner sc) {
        while (true) {
            System.out.println("\n--- VOTING CENTER NETWORK MAP ---");
            System.out.println("1. Show All Voting Centers and Distances");
            System.out.println("2. Check if HQ Can Reach All Centers");
            System.out.println("3. Check for Connection Loops");
            System.out.println("4. Find the Most Efficient Cable Laying Plan");
            System.out.println("5. Back to Main Menu");
            System.out.print("Select action (1-5): ");
            int option = sc.nextInt(); sc.nextLine();
            if (option == 5) break;
            switch (option) {
                case 1:
                    for (String node : networkGraph.nodes) {
                        System.out.print(node + " -> ");
                        for (Edge e : networkGraph.adjList.getOrDefault(node, new ArrayList<>())) {
                            System.out.print(e.dest + "(" + e.weight + "km) ");
                        }
                        System.out.println();
                    }
                    System.out.println("\nMatrix:");
                    networkGraph.printAdjacencyMatrix();
                    break;
                case 2:
                    System.out.println("BFS: " + bfs(networkGraph, "HQ"));
                    break;
                case 3:
                    boolean cycle = dfsCycle(networkGraph, "HQ", null, new HashSet<>());
                    System.out.println("Cycle detected? " + cycle);
                    System.out.println("Connected components count: " + countConnectedComponents(networkGraph));
                    break;
                case 4:
                    System.out.println("Kruskal MST:");
                    for (Edge e : kruskalMST(networkGraph)) System.out.println("  " + e.src + "--" + e.dest + " (" + e.weight + "km)");
                    System.out.println("Prim MST:");
                    for (Edge e : primMST(networkGraph)) System.out.println("  " + e.src + "--" + e.dest + " (" + e.weight + "km)");
                    break;
                default:
                    System.out.println("Invalid selection.");
            }
        }
    }

    private static void handleRoutesScheduling(Scanner sc) {
        while (true) {
            System.out.println("\n--- DELIVERY ROUTES & WORK SCHEDULES ---");
            System.out.println("1. Find Fastest Delivery Route between Centers");
            System.out.println("2. Find Route with Best Cost Discounts");
            System.out.println("3. Show Distance Table between All Centers");
            System.out.println("4. Create Orderly Step-by-Step Task Schedule");
            System.out.println("5. Find Closely Connected Group of Hubs");
            System.out.println("6. Back to Main Menu");
            System.out.print("Select action (1-6): ");
            int option = sc.nextInt(); sc.nextLine();
            if (option == 6) break;
            switch (option) {
                case 1:
                    System.out.print("Source node: ");
                    String s = sc.nextLine();
                    if (!networkGraph.nodes.contains(s)) break;
                    System.out.println("Shortest: " + dijkstra(networkGraph, s));
                    break;
                case 2:
                    Graph bfGraph = new Graph();
                    bfGraph.addEdge("HQ", "A", 10);
                    bfGraph.addEdge("A", "B", -3);
                    bfGraph.addEdge("B", "S1", 2);
                    bfGraph.addEdge("HQ", "S1", 15);
                    bfGraph.buildMatrix();
                    boolean[] hasCycle = new boolean[1];
                    System.out.println("Bellman-Ford from HQ: " + bellmanFord(bfGraph, "HQ", hasCycle));
                    System.out.println("Negative cycle? " + hasCycle[0]);
                    break;
                case 3:
                    int[][] fw = floydWarshall(networkGraph);
                    for (int i = 0; i < fw.length; i++) {
                        System.out.println(Arrays.toString(fw[i]));
                    }
                    break;
                case 4:
                    List<int[]> edges = new ArrayList<>();
                    edges.add(new int[]{0, 1}); edges.add(new int[]{1, 2});
                    edges.add(new int[]{2, 3}); edges.add(new int[]{3, 4});
                    System.out.println("Scheduling Order: " + topologicalSort(5, edges));
                    break;
                case 5:
                    DirectedGraph dg = new DirectedGraph(4);
                    dg.addEdge(0, 1); dg.addEdge(1, 2); dg.addEdge(2, 0); dg.addEdge(2, 3);
                    System.out.println("SCCs: " + dg.getSCCs());
                    break;
                default:
                    System.out.println("Invalid selection.");
            }
        }
    }

    private static void handleSortingBenchmarks(Scanner sc) {
        while (true) {
            System.out.println("\n--- RANKINGS & ORGANIZING TOOLS ---");
            System.out.println("1. Sort Voters by ID Number");
            System.out.println("2. Sort Candidates by Vote Count");
            System.out.println("3. Sort Candidates using Heap Method");
            System.out.println("4. Sort Voter IDs using Digit-by-Digit Method");
            System.out.println("5. Run Speed Test on Different Sorting Methods");
            System.out.println("6. Back to Main Menu");
            System.out.print("Select action (1-6): ");
            int option = sc.nextInt(); sc.nextLine();
            if (option == 6) break;
            switch (option) {
                case 1:
                    List<VoterRecord> c = new ArrayList<>(voterList);
                    mergeSortVoters(c);
                    for (VoterRecord vr : c) System.out.println("  " + vr);
                    break;
                case 2:
                    List<CandidateVote> cv = new ArrayList<>(candidateList);
                    quickSortCandidates(cv, 0, cv.size() - 1);
                    for (CandidateVote cand : cv) System.out.println("  " + cand);
                    break;
                case 3:
                    List<CandidateVote> ch = new ArrayList<>(candidateList);
                    heapSortCandidates(ch);
                    for (CandidateVote cand : ch) System.out.println("  " + cand);
                    break;
                case 4:
                    int[] ids = new int[voterList.size()];
                    for (int i = 0; i < ids.length; i++) ids[i] = voterList.get(i).id;
                    radixSortArray(ids);
                    System.out.println(Arrays.toString(ids));
                    break;
                case 5:
                    runSortBenchmark();
                    break;
                default:
                    System.out.println("Invalid selection.");
            }
        }
    }

    private static void handleResourceOptimization(Scanner sc) {
        while (true) {
            System.out.println("\n--- CAMPAIGN BUDGET & RESOURCE PLANNER ---");
            System.out.println("1. Schedule Worker Training Sessions");
            System.out.println("2. Plan Campaign Budget (Fractional)");
            System.out.println("3. Allocate Equipment to Voting Stations");
            System.out.println("4. Compress Large Files to Save Space");
            System.out.println("5. Compare Similarity of Two Logs");
            System.out.println("6. Find Longest Streak of Increasing Turnout");
            System.out.println("7. Find Best Order to Multiply Matrices");
            System.out.println("8. Find Close Matches in Voter Registry");
            System.out.println("9. Compare Quick vs Smart Coin Change Methods");
            System.out.println("10. Back to Main Menu");
            System.out.print("Select (1-10): ");
            int option = sc.nextInt(); sc.nextLine();
            if (option == 10) break;
            switch (option) {
                case 1:
                    List<Activity> acts = new ArrayList<>();
                    acts.add(new Activity("A", 9, 11)); acts.add(new Activity("B", 10, 12));
                    List<Activity> sel = activitySelection(acts);
                    for (Activity a : sel) System.out.println("  " + a.name + " (" + a.start + "-" + a.end + ")");
                    break;
                case 2:
                    List<KnapsackItem> items = new ArrayList<>();
                    items.add(new KnapsackItem("A", 100, 20));
                    List<String> alloc = new ArrayList<>();
                    System.out.println("Value: " + fractionalKnapsack(items, 50, alloc));
                    break;
                case 3:
                    System.out.println("Max Efficiency: " + knapsack01(new int[]{10, 20, 30}, new int[]{60, 100, 120}, 50));
                    break;
                case 4:
                    System.out.print("Text: ");
                    String text = sc.nextLine();
                    Map<Character, Integer> f = new HashMap<>();
                    for (char ch : text.toCharArray()) f.put(ch, f.getOrDefault(ch, 0) + 1);
                    HuffmanNode root = buildHuffmanTree(f);
                    Map<Character, String> codes = new HashMap<>();
                    buildHuffmanCodes(root, "", codes);
                    String enc = huffmanEncode(text, codes);
                    System.out.println("Compressed: " + enc + " | Decoded: " + huffmanDecode(root, enc));
                    break;
                case 5:
                    System.out.println("LCS: " + lcs("ABCDE", "ACE"));
                    break;
                case 6:
                    System.out.println("LIS: " + lis(new int[]{10, 22, 9, 33, 21, 50, 41, 60}));
                    break;
                case 7:
                    System.out.println("MCM: " + mcm(new int[]{10, 20, 30, 40}));
                    break;
                case 8:
                    System.out.println("Edit Distance: " + editDistance("kitten", "sitting"));
                    break;
                case 9:
                    int[] coins = {4, 3, 1};
                    System.out.println("Greedy result for 6: " + coinChangeGreedy(coins, 6));
                    List<Integer> dpr = new ArrayList<>();
                    coinChangeTabulation(new int[]{1, 3, 4}, 6, dpr);
                    System.out.println("DP Tabulation result for 6: " + dpr);
                    break;
                default:
                    System.out.println("Invalid selection.");
            }
        }
    }
}
