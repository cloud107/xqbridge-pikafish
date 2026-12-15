// Run after :app:compileDebugKotlin, using app/build/tmp/kotlin-classes/debug and kotlin-stdlib on the classpath.
// java -cp "$CP" scripts/BuildOpeningBook.java ccpd.zip app/src/main/assets/openings.bin
// Source and license: app/src/main/assets/openings.txt
import com.local.xqbridge.chess.*;
import java.io.*;
import java.nio.charset.Charset;
import java.util.*;
import java.util.zip.*;

class BuildOpeningBook {
    static final XiangqiRules rules = XiangqiRules.INSTANCE;
    static final int LIMIT = 24;
    static final Map<Long,Map<Integer,Integer>> positions = new TreeMap<>();
    static final Set<String> seen = new HashSet<>();

    static void add(String pgn) {
        if (!pgn.contains("[FEN \"" + XiangqiRules.START_FEN + "\"]")) return;
        String body = pgn.replaceAll("(?m)^\\[.*$", "").replaceAll("(?s)\\{.*?\\}", "")
            .replaceAll("\\d+\\.", " ").replaceAll("[!?+]", "").trim();
        if (body.isEmpty() || !seen.add(body.replaceAll("\\s+", ""))) return;
        int[][] board = rules.binitToBoard(XiangqiRules.STANDARD_BINIT);
        int side = XiangqiRules.SIDE_RED;
        int ply = 0;
        for (String token : body.split("\\s+")) {
            if (ply++ >= LIMIT) break;
            ChessMove m = rules.parseMoveToken(board,side,token);
            if (m == null) break;
            long key = side;
            for (int[] row:board) for (int cell:row) key = (key ^ (cell+2)) * 1099511628211L;
            int id = (m.getFr()*9+m.getFc())*90+m.getTr()*9+m.getTc();
            positions.computeIfAbsent(key,k -> new TreeMap<>()).merge(id,1,Integer::sum);
            board = rules.applyMove(board,m);
            side = rules.oppositeSide(side);
        }
    }

    public static void main(String[] args) throws Exception {
        try (ZipFile z = new ZipFile(args[0])) {
            var entries=z.entries();
            while (entries.hasMoreElements()) {
                var e=entries.nextElement();
                String name=e.getName();
                if (!name.endsWith(".pgn") || !(name.contains("/Dataset/開局/") || name.contains("/Dataset/對局/"))) continue;
                try (var input=z.getInputStream(e)) { add(new String(input.readAllBytes(), Charset.forName("MS950"))); }
            }
        }
        try (var out=new DataOutputStream(new BufferedOutputStream(new FileOutputStream(args[1])))) {
            out.writeInt(LIMIT);
            out.writeInt(positions.size());
            for (var entry:positions.entrySet()) {
                out.writeLong(entry.getKey());
                out.writeByte(entry.getValue().size());
                for (var pair:entry.getValue().entrySet()) {
                    out.writeShort(pair.getKey());
                    out.writeShort(pair.getValue());
                }
            }
        }
        System.out.println("positions="+positions.size()+" initial="+positions.values().stream().mapToInt(m->m.values().stream().mapToInt(v->v).sum()).max());
    }
}
