package pt.uminho.mapq.auditoria;

import org.apache.camel.main.Main;

import pt.uminho.mapq.comum.Arranque;

/** Nó de auditoria: só arranca no teste de recombinação do pipeline (docker-compose.recombinar.yml). */
public final class NoAuditoria {

    private NoAuditoria() {
    }

    public static void main(String[] args) throws Exception {
        Main main = Arranque.preparar("auditoria", false);
        main.configure().addRoutesBuilder(new RotasAuditoria());
        main.run(args);
    }
}
