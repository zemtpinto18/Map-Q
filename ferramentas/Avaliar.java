import java.nio.file.*; import java.time.*; import java.util.*; import java.util.stream.*;
import pt.uminho.mapq.avaliacao.*; import pt.uminho.mapq.avaliacao.gtfs.*;
import pt.uminho.mapq.avaliacao.csv.ValidadorCsv; import pt.uminho.mapq.avaliacao.geojson.ValidadorGeoJson; import pt.uminho.mapq.avaliacao.kml.ValidadorKml;
/**
 * Avalia um ficheiro como a F3 (validação) e a F4 (classificação) do MAP-Q, sem Kafka nem base de dados, com as
 * regras por omissão. Serve para experimentar ficheiros reais descarregados do portal MAP.
 *
 * Uso (depois de "mvn package"; no Windows, trocar ":" por ";"):
 *   java -cp "target/classes:target/lib/*" ferramentas/Avaliar.java GTFS ficheiro.zip [semLicenca] [AAAA-MM-DD]
 * Formatos: GTFS, CSV, GEOJSON, KML. "semLicenca" junta a falha F06 (RN07), como faria um dataset sem licença
 * no catálogo; a data é a do dia da validação (por omissão, hoje). A regularidade não entra (não há histórico).
 */
public class Avaliar { public static void main(String[] a) throws Exception {
  String fmt=a[0]; byte[] d=Files.readAllBytes(Path.of(a[1])); boolean semLic=java.util.Arrays.asList(a).contains("semLicenca");
  RegrasQualidade r=RegrasQualidade.porOmissao(); LocalDate hoje=java.util.Arrays.stream(a).skip(2).filter(x->x.matches("\\d{4}-\\d{2}-\\d{2}")).map(LocalDate::parse).findFirst().orElse(LocalDate.now());
  List<Falha> f=new ArrayList<>(); long t0=System.currentTimeMillis();
  switch(fmt){
    case "GTFS"->{FeedGtfs feed=FeedGtfs.ler(d); f.addAll(new VerificacaoCompletude().verificar(feed,r));
      if(f.stream().noneMatch(x->x.gravidade()==Falha.Gravidade.BLOQUEANTE)) for(VerificacaoGtfs v:List.of(new VerificacaoValores(),
        new VerificacaoAtualidade(Clock.fixed(hoje.atStartOfDay(ZoneOffset.UTC).toInstant(),ZoneOffset.UTC)),new VerificacaoConsistencia(),new VerificacaoConformidade())) f.addAll(v.verificar(feed,r));}
    case "CSV"->f.addAll(ValidadorCsv.validar(d,r,hoje));
    case "GEOJSON"->f.addAll(ValidadorGeoJson.validar(d,r,hoje));
    case "KML"->f.addAll(ValidadorKml.validar(d,r,hoje));
  }
  if(semLic) f.add(Falha.importante(Falha.Dimensao.CONFORMIDADE,"F06","",0,"O dataset não tem licença definida (RN07)"));
  f=r.soLigadas(f);
  var cl=new ClassificadorQualidade().classificar(f,r,List.of());
  System.out.printf("%s  %s: selo %s, pontuação %d (média %d)  [%d ms]%n",fmt,a[1],cl.bloqueante()?"REJEITADO":cl.selo(),cl.pontuacao(),cl.media(),System.currentTimeMillis()-t0);
  System.out.println("  por dimensão: "+cl.porDimensao());
  Map<String,List<Falha>> g=f.stream().collect(Collectors.groupingBy(Falha::regra,TreeMap::new,Collectors.toList()));
  g.forEach((k,l)->{System.out.printf("  %-4s %-10s x%-5d %s%n",k,l.get(0).gravidade(),l.size(),l.get(0).mensagem()+(l.get(0).ficheiro()==null||l.get(0).ficheiro().isEmpty()?"":" ["+l.get(0).ficheiro()+(l.get(0).linha()>0?":"+l.get(0).linha():"")+"]"));
    l.stream().skip(1).limit(2).forEach(x->System.out.printf("  %-4s %-10s       %s%n","","",x.mensagem()+(x.linha()>0?" [l."+x.linha()+"]":"")));});
}}
