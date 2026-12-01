package pt.uminho.mapq.avaliacao.gtfs;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import pt.uminho.mapq.avaliacao.Falha;
import pt.uminho.mapq.avaliacao.Falha.Dimensao;
import pt.uminho.mapq.avaliacao.RegrasQualidade;

/**
 * Uma verificação de qualidade sobre um feed GTFS: um filter dentro da rota GTFS do Motor de validação.
 * Recebe o feed e as regras, devolve falhas, e não guarda estado entre envios.
 */
public interface VerificacaoGtfs {

    Dimensao dimensao();

    List<Falha> verificar(FeedGtfs feed, RegrasQualidade regras);

    /** Junta falhas, guardando no máximo N ocorrências por regra e um resumo do resto. */
    final class Coletor {
        private final List<Falha> falhas = new ArrayList<>();
        private final Map<String, Integer> contagem = new HashMap<>();
        private final Map<String, Falha> primeira = new HashMap<>();
        private final int max;

        public Coletor(RegrasQualidade regras) {
            this.max = regras.maxOcorrenciasPorRegra();
        }

        public void add(Falha f) {
            int n = contagem.merge(f.regra(), 1, Integer::sum);
            primeira.putIfAbsent(f.regra(), f);
            if (n <= max) {
                falhas.add(f);
            }
        }

        public List<Falha> resultado() {
            List<Falha> out = new ArrayList<>(falhas);
            contagem.forEach((regra, n) -> {
                if (n > max) {
                    Falha p = primeira.get(regra);
                    out.add(new Falha(p.dimensao(), regra, p.gravidade(), p.ficheiro(), 0,
                            "Mais " + (n - max) + " ocorrências desta regra não listadas"));
                }
            });
            return out;
        }
    }
}
