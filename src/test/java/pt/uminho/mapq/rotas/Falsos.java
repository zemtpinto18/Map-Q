package pt.uminho.mapq.rotas;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import pt.uminho.mapq.avaliacao.ClassificadorQualidade.Classificacao;
import pt.uminho.mapq.avaliacao.Falha;
import pt.uminho.mapq.avaliacao.RegrasQualidade;
import pt.uminho.mapq.comum.BaseDados;
import pt.uminho.mapq.comum.ClienteEstadoEnvio;
import pt.uminho.mapq.comum.EstadoEnvio;
import pt.uminho.mapq.comum.Formato;

/** Substitutos da base de dados e do Gestor do estado do envio, para testar as rotas sem os serviços reais. */
final class Falsos {

    private Falsos() {
    }

    /** Base de dados em memória: só os métodos que os filters usam, e regista o que lhe pedem. */
    static class Bd extends BaseDados {
        final List<String> pedidos = new ArrayList<>();
        long proximoAlerta = 1;
        boolean avisado;

        Bd() {
            super("jdbc:falso", "", "");
        }

        @Override
        public Optional<Fonte> autenticarFonte(String id, String chave) {
            return "cm-braga".equals(id) && "demo-cm-braga".equals(chave)
                    ? Optional.of(new Fonte("cm-braga", "Câmara Municipal de Braga", "dados@cm-braga.exemplo.pt"))
                    : Optional.empty();
        }

        @Override
        public void registarTentativaRecusada(String fonte, String nomeFicheiro, long tamanho, int codigoHttp,
                                              String motivo) {
            pedidos.add("recusada " + codigoHttp);
        }

        @Override
        public Optional<String[]> fonteEFormatoDoDataset(String dataset) {
            return "braga-rede-tp".equals(dataset) ? Optional.of(new String[] {"cm-braga", "GTFS"}) : Optional.empty();
        }

        @Override
        public List<String> datasetsDaFonte(String fonte, Formato formato) {
            return formato == Formato.GTFS ? List.of("braga-rede-tp") : List.of();
        }

        @Override
        public List<String> formatosDaFonte(String fonte) {
            return List.of("braga-rede-tp (GTFS)");
        }

        @Override
        public void registarEnvio(String id, Fonte fonte, String dataset, Formato formato, String referencia,
                                  String nomeFicheiro, long tamanho) {
            pedidos.add("registarEnvio " + dataset);
        }

        @Override
        public List<Integer> intervalosAteEnvio(String envioId, int quantos) {
            return List.of(28, 31);
        }

        @Override
        public RegrasQualidade regrasAtivas() {
            return RegrasQualidade.porOmissao();
        }

        @Override
        public RegrasQualidade regras(String versao) {
            return RegrasQualidade.porOmissao();
        }

        @Override
        public Optional<String> licencaDoDataset(String dataset) {
            return Optional.of("CC-BY-4.0");
        }

        @Override
        public void gravarResultados(String envioId, String versaoRegras, List<Falha> falhas) {
            pedidos.add("gravarResultados " + falhas.size());
        }

        @Override
        public void gravarClassificacao(String envioId, String versaoRegras, Classificacao cl) {
            pedidos.add("gravarClassificacao " + cl.selo());
        }

        @Override
        public void atualizarCatalogo(String dataset, String envioId, Classificacao cl) {
            pedidos.add("atualizarCatalogo " + cl.selo());
        }

        @Override
        public Optional<Long> registarAlerta(String envioId, String fonte, String dataset, String tipo,
                                             String gravidade, String chave, String motivo, String recebidoEm) {
            pedidos.add("registarAlerta " + tipo);
            return Optional.of(proximoAlerta++);
        }

        @Override
        public int resolverAlertas(String dataset, String envioId, List<String> tipos, String recebidoEm) {
            pedidos.add("resolverAlertas " + tipos);
            return tipos.size();
        }

        @Override
        public Optional<String> contactoDaFonte(String id) {
            return Optional.of("dados@" + id + ".exemplo.pt");
        }

        @Override
        public boolean registarAvisos(long alertaId, String destinatario, String fonte, String texto) {
            pedidos.add("registarAvisos " + alertaId);
            boolean novo = !avisado;
            avisado = true;
            return novo;
        }
    }

    /** Gestor do estado do envio: regista as mudanças pedidas. */
    static class Estado extends ClienteEstadoEnvio {
        final List<EstadoEnvio> mudancas = new ArrayList<>();

        Estado() {
            super("http://gestor-de-teste");
        }

        @Override
        public void mudar(String id, EstadoEnvio novo, String motivo) {
            mudancas.add(novo);
        }
    }
}
