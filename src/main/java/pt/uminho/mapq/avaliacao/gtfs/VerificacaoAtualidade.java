package pt.uminho.mapq.avaliacao.gtfs;

import java.time.Clock;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

import pt.uminho.mapq.avaliacao.ClassificadorQualidade;
import pt.uminho.mapq.avaliacao.Falha;
import pt.uminho.mapq.avaliacao.Falha.Dimensao;
import pt.uminho.mapq.avaliacao.RegrasQualidade;

/** UC2.3 Validar atualidade: o calendário ainda está em vigor (RN01) e não está prestes a expirar (RN10). */
public final class VerificacaoAtualidade implements VerificacaoGtfs {

    private final Clock relogio;

    public VerificacaoAtualidade(Clock relogio) {
        this.relogio = relogio;
    }

    @Override
    public Dimensao dimensao() {
        return Dimensao.ATUALIDADE;
    }

    @Override
    public List<Falha> verificar(FeedGtfs feed, RegrasQualidade regras) {
        Coletor c = new Coletor(regras);
        LocalDate hoje = LocalDate.now(relogio);
        LocalDate ultimaData = null;
        for (Map<String, String> l : feed.linhas("calendar.txt")) {
            ultimaData = max(ultimaData, VerificacaoValores.data(l.get("end_date")));
        }
        for (Map<String, String> l : feed.linhas("calendar_dates.txt")) {
            if ("1".equals(l.get("exception_type"))) {
                ultimaData = max(ultimaData, VerificacaoValores.data(l.get("date")));
            }
        }
        String ficheiro = feed.tem("calendar.txt") ? "calendar.txt" : "calendar_dates.txt";
        if (ultimaData == null) {
            c.add(Falha.importante(Dimensao.ATUALIDADE, "A03", ficheiro, 0,
                    "Não foi possível determinar até quando o serviço está em vigor"));
        } else if (ultimaData.isBefore(hoje)) {
            c.add(Falha.importante(Dimensao.ATUALIDADE, ClassificadorQualidade.REGRA_EXPIRADO, ficheiro, 0,
                    "O calendário expirou em " + ultimaData + " (RN01)"));
        } else if (!ultimaData.isAfter(hoje.plusDays(regras.diasAvisoExpiracao()))) {
            c.add(Falha.aviso(Dimensao.ATUALIDADE, ClassificadorQualidade.REGRA_A_EXPIRAR, ficheiro, 0,
                    "O calendário expira em " + ultimaData + ", dentro de " + regras.diasAvisoExpiracao() + " dias (RN10)"));
        }
        return c.resultado();
    }

    private static LocalDate max(LocalDate a, LocalDate b) {
        if (a == null) {
            return b;
        }
        return b == null || a.isAfter(b) ? a : b;
    }
}
