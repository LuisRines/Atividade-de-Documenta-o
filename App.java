import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;

import java.io.*;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;

public class App {

    // Porta padrão para o servidor HTTP
    static final int PORT = 8080;
    // Nome do arquivo CSV onde as tarefas serão salvas
    static final String CSV = "data_tasks.csv";
    // Capacidade máxima de tarefas armazenadas
    static final int MAX = 5000;

    // Arrays estáticos para armazenar os dados das tarefas
    static String[] ids = new String[MAX];
    static String[] titulos = new String[MAX];
    static String[] descrs = new String[MAX];
    static int[] status = new int[MAX];     // status: 0 TODO, 1 DOING, 2 DONE
    static long[] criados = new long[MAX];  // timestamp da criação da tarefa
    static int n = 0; // contador do número atual de tarefas

    public static void main(String[] args) throws Exception {
        carregar(); // carrega tarefas do arquivo CSV (se existir)

        // cria o servidor HTTP na porta definida
        HttpServer server = HttpServer.create(new InetSocketAddress(PORT), 0);
        server.createContext("/", new RootHandler());          // página principal
        server.createContext("/api/tasks", new ApiTasksHandler());  // API para manipular tarefas
        server.setExecutor(null); // usa executor padrão (single-thread)
        System.out.println("Servindo em http://localhost:" + PORT);
        server.start(); // inicia o servidor
    }

    // Handler para servir a página HTML inicial (interface do Kanban)
    static class RootHandler implements HttpHandler {
        @Override public void handle(HttpExchange ex) throws IOException {
            if (!"GET".equalsIgnoreCase(ex.getRequestMethod())) {
                send(ex, 405, ""); // método não permitido
                return;
            }
            byte[] body = INDEX_HTML.getBytes(StandardCharsets.UTF_8);
            ex.getResponseHeaders().set("Content-Type", "text/html; charset=utf-8");
            ex.sendResponseHeaders(200, body.length);
            try (OutputStream os = ex.getResponseBody()) { os.write(body); }
        }
    }

    // Handler da API para CRUD das tarefas
    static class ApiTasksHandler implements HttpHandler {
        @Override public void handle(HttpExchange ex) throws IOException {
            String method = ex.getRequestMethod();
            URI uri = ex.getRequestURI();
            String path = uri.getPath();

            try {
                // GET /api/tasks => retorna lista JSON de tarefas
                if ("GET".equals(method) && "/api/tasks".equals(path)) {
                    sendJson(ex, 200, listarJSON());
                    return;
                }

                // POST /api/tasks => cria nova tarefa
                if ("POST".equals(method) && "/api/tasks".equals(path)) {
                    String body = new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
                    String titulo = jsonGet(body, "titulo");
                    String descricao = jsonGet(body, "descricao");
                    if (titulo == null || titulo.isBlank()) {
                        sendJson(ex, 400, "{\"error\":\"titulo obrigatório\"}");
                        return;
                    }
                    Map<String, Object> t = criar(titulo, descricao == null ? "" : descricao);
                    salvar(); // salva no CSV
                    sendJson(ex, 200, toJsonTask(t));
                    return;
                }

                // PATCH /api/tasks/{id}/status => atualiza status da tarefa
                if ("PATCH".equals(method) && path.startsWith("/api/tasks/") && path.endsWith("/status")) {
                    String id = path.substring("/api/tasks/".length(), path.length() - "/status".length());
                    String body = new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
                    String stStr = jsonGet(body, "status");
                    if (stStr == null) {
                        sendJson(ex, 400, "{\"error\":\"status ausente\"}");
                        return;
                    }
                    int st = clampStatus(parseIntSafe(stStr, 0));
                    int i = findIdxById(id);
                    if (i < 0) {
                        sendJson(ex, 404, "{\"error\":\"not found\"}");
                        return;
                    }
                    status[i] = st;
                    salvar();
                    sendJson(ex, 200, toJsonTask(mapOf(i)));
                    return;
                }

                // DELETE /api/tasks/{id} => remove tarefa
                if ("DELETE".equals(method) && path.startsWith("/api/tasks/")) {
                    String id = path.substring("/api/tasks/".length());
                    int i = findIdxById(id);
                    if (i < 0) {
                        sendJson(ex, 404, "{\"error\":\"not found\"}");
                        return;
                    }
                    // remove tarefa do array, movendo itens seguintes para trás
                    for (int k = i; k < n - 1; k++) {
                        ids[k] = ids[k+1]; titulos[k] = titulos[k+1]; descrs[k] = descrs[k+1];
                        status[k] = status[k+1]; criados[k] = criados[k+1];
                    }
                    n--;
                    salvar();
                    sendJson(ex, 204, ""); // No Content
                    return;
                }

                send(ex, 404, ""); // rota não encontrada
            } catch (Exception e) {
                e.printStackTrace();
                sendJson(ex, 500, "{\"error\":\"server\"}"); // erro interno do servidor
            }
        }
    }

    // HTML da interface do usuário para o Kanban (em string)
    static final String INDEX_HTML = """
<!doctype html>
<html lang="pt-BR">
<head>
<meta charset="utf-8"/>
<meta name="viewport" content="width=device-width,initial-scale=1"/>
<title>Kanban Local (sem framework)</title>
<style>
  :root{--bg:#f6f7fb;--card:#fff;--muted:#666;}
  *{box-sizing:border-box} body{margin:0;font:16px system-ui,Segoe UI,Roboto,Arial;background:var(--bg)}
  header{background:#111;color:#fff;padding:12px 16px}
  .wrap{max-width:1100px;margin:0 auto;padding:16px}
  form{display:flex;gap:8px;flex-wrap:wrap;margin:12px 0}
  input,textarea,button,select{border:1px solid #ddd;border-radius:10px;padding:10px;font:inherit}
  textarea{min-width:260px;min-height:40px}
  button{cursor:pointer}
  .board{display:grid;grid-template-columns:repeat(3,1fr);gap:16px}
  .col{background:var(--card);border-radius:14px;box-shadow:0 6px 16px rgba(0,0,0,.06);padding:12px}
  .col h2{margin:6px 4px 10px}
  .task{border:1px solid #eee;border-radius:12px;background:#fafafa;margin:8px 0;padding:10px}
  .row{display:flex;gap:8px;flex-wrap:wrap;align-items:center}
  small{color:var(--muted)}
  .pill{font-size:.75rem;padding:2px 8px;border-radius:999px;background:#eef;border:1px solid #dde}
</style>
</head>
<body>
<header><b>Kanban Local</b> — Gestão de Atividades</header>
<div class="wrap">

  <h3>Nova tarefa</h3>
  <form id="f">
    <input id="t" placeholder="Título" required>
    <textarea id="d" placeholder="Descrição (opcional)"></textarea>
    <button>Adicionar</button>
  </form>

  <div class="board">
    <div class="col"><h2>To-Do</h2><div id="todo"></div></div>
    <div class="col"><h2>Doing</h2><div id="doing"></div></div>
    <div class="col"><h2>Done</h2><div id="done"></div></div>
  </div>

</div>

<script>
const API = "/api/tasks";

// Função para listar tarefas do servidor e renderizar
async function listar(){
  const r = await fetch(API);
  const data = await r.json();
  render(data);
}

// Cria um elemento HTML a partir de string
function el(html){
  const t = document.createElement('template');
  t.innerHTML = html.trim();
  return t.content.firstChild;
}

// Escapa caracteres especiais para evitar injeção HTML
function escapeHtml(s){
  return s.replace(/[&<>\"']/g, c => ({
    '&':'&amp;',
    '<':'&lt;',
    '>':'&gt;',
    '\"':'&quot;',
    "'":'&#039;'
  }[c]));
}

// Cria o card visual de cada tarefa
function card(t){
  const div = el(`<div class="task">
      <strong>${escapeHtml(t.titulo)}</strong>
      <div class="row">
        <span class="pill">${['TODO','DOING','DONE'][t.status] || t.status}</span>
        <small>criado: ${new Date(t.criadoEm).toLocaleString()}</small>
      </div>
      <p>${escapeHtml(t.descricao||'')}</p>
      <div class="row">
        ${t.status!==0?'<button data-prev>◀</button>':''}
        ${t.status!==2?'<button data-next>▶</button>':''}
        <button data-del>Excluir</button>
      </div>
  </div>`);

  // Botões para mover tarefa entre estados e excluir
  if(div.querySelector('[data-prev]')){
    div.querySelector('[data-prev]').onclick=()=>mover(t.id, t.status===2?1:0);
  }
  if(div.querySelector('[data-next]')){
    div.querySelector('[data-next]').onclick=()=>mover(t.id, t.status===0?1:2);
  }
  div.querySelector('[data-del]').onclick=()=>excluir(t.id);
  return div;
}

// Renderiza todas as tarefas nas colunas certas
function render(arr){
  ['todo','doing','done'].forEach(id=>document.getElementById(id).innerHTML='');
  arr.filter(x=>x.status===0).forEach(x=>document.getElementById('todo').appendChild(card(x)));
  arr.filter(x=>x.status===1).forEach(x=>document.getElementById('doing').appendChild(card(x)));
  arr.filter(x=>x.status===2).forEach(x=>document.getElementById('done').appendChild(card(x)));
}

// Evento para envio do formulário de nova tarefa
document.getElementById('f').onsubmit=async (e)=>{
  e.preventDefault();
  const titulo = document.getElementById('t').value.trim();
  const descricao = document.getElementById('d').value.trim();
  if(!titulo) return;
  await fetch(API,{method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify({titulo,descricao})});
  e.target.reset(); listar();
};

// Função para mover a tarefa para outro status via PATCH
async function mover(id,status){
  await fetch(`${API}/${id}/status`,{method:'PATCH',headers:{'Content-Type':'application/json'},body:JSON.stringify({status})});
  listar();
}

// Função para excluir uma tarefa via DELETE
async function excluir(id){
  await fetch(`${API}/${id}`,{method:'DELETE'}); listar();
}

listar(); // inicializa listando tarefas
</script>
</body>
</html>
""";

    // Carrega tarefas do arquivo CSV para os arrays
    static void carregar() {
        n = 0;
        Path p = Paths.get(CSV);
        if (!Files.exists(p)) return; // se não existe arquivo, retorna
        try (BufferedReader br = Files.newBufferedReader(p, StandardCharsets.UTF_8)) {
            String line;
            while ((line = br.readLine()) != null) {
                if (line.isBlank() || line.startsWith("id;")) continue; // pula cabeçalho e linhas vazias
                String[] a = splitCsv(line);
                if (a.length < 5) continue; // linha inválida
                if (n >= MAX) break; // limite de capacidade
                ids[n] = a[0];
                titulos[n] = a[1];
                descrs[n] = a[2];
                status[n] = clampStatus(parseIntSafe(a[3], 0));
                criados[n] = parseLongSafe(a[4], System.currentTimeMillis());
                n++;
            }
        } catch (IOException e) {
            System.out.println("Falha ao ler CSV: " + e.getMessage());
        }
    }

    // Salva todas as tarefas atuais no arquivo CSV
    static void salvar() {
        Path p = Paths.get(CSV);
        try {
            if (p.getParent()!=null) Files.createDirectories(p.getParent());
            try (BufferedWriter bw = Files.newBufferedWriter(p, StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING)) {
                bw.write("id;titulo;descricao;status;criadoEm\n");
                for (int i = 0; i < n; i++) {
                    bw.write(esc(ids[i]) + ";" + esc(titulos[i]) + ";" + esc(descrs[i]) + ";"
                            + status[i] + ";" + criados[i] + "\n");
                }
            }
        } catch (IOException e) {
            System.out.println("Falha ao salvar CSV: " + e.getMessage());
        }
    }

    // Cria uma nova tarefa e adiciona nos arrays
    static Map<String, Object> criar(String titulo, String descr) {
        if (n >= MAX) throw new RuntimeException("Capacidade cheia");
        String id = UUID.randomUUID().toString().substring(0,8);
        ids[n]=id; titulos[n]=titulo; descrs[n]=descr; status[n]=0; criados[n]=System.currentTimeMillis();
        n++;
        return mapOf(n-1);
    }

    // Busca índice da tarefa pelo ID
    static int findIdxById(String id){
        for (int i=0;i<n;i++) if (ids[i].equals(id)) return i;
        return -1;
    }

    // Retorna um Map com dados da tarefa no índice i
    static Map<String,Object> mapOf(int i){
        Map<String,Object> m=new LinkedHashMap<>();
        m.put("id", ids[i]); m.put("titulo", titulos[i]); m.put("descricao", descrs[i]);
        m.put("status", status[i]); m.put("criadoEm", criados[i]);
        return m;
    }

    // Monta JSON array com todas as tarefas
    static String listarJSON(){
        StringBuilder sb = new StringBuilder("[");
        for (int i=0;i<n;i++){
            if (i>0) sb.append(',');
            sb.append(toJsonTask(mapOf(i)));
        }
        sb.append(']');
        return sb.toString();
    }

    // Converte uma tarefa em JSON string
    static String toJsonTask(Map<String,Object> t){
        return "{\"id\":\""+jsonEsc((String)t.get("id"))+"\"," +
                "\"titulo\":\""+jsonEsc((String)t.get("titulo"))+"\"," +
                "\"descricao\":\""+jsonEsc((String)t.get("descricao"))+"\"," +
                "\"status\":" + t.get("status") + "," +
                "\"criadoEm\":" + t.get("criadoEm") + "}";
    }

    // Extrai valor de uma chave JSON simples do corpo recebido (não robusto)
    static String jsonGet(String body, String key){
        if (body == null) return null;
        String s = body.trim();
        if (s.startsWith("{")) s = s.substring(1);
        if (s.endsWith("}")) s = s.substring(0, s.length()-1);

        List<String> parts = new ArrayList<>();
        StringBuilder cur = new StringBuilder();
        boolean inQ = false;
        for (int i=0;i<s.length();i++){
            char c = s.charAt(i);
            if (c=='"' && (i==0 || s.charAt(i-1

