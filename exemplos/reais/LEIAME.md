# Dados reais do portal MAP (Minho Access Point)

Ficheiros descarregados do portal MAP para testar o MAP-Q com dados reais (ver `docs/ALTERACOES_M3.md`,
secção 5). Usados no grupo "Dados reais" dos exemplos do painel e no `demo.sh`. Não foram alterados.

| Ficheiro | Dataset no portal | Publicador | Descarregado em | Licença |
|---|---|---|---|---|
| `guimaraes-guimabus.zip` (`xi_gmr_gtfs_complete.zip`) | Rede de Transporte Público Guimabus (GTFS) | Câmara Municipal de Guimarães / GUIMABUS | 11/12/2026 | CC BY (http://www.opendefinition.org/licenses/cc-by) |
| `guimaraes-contadores.csv` | Contadores de Mobilidade de Guimarães (CSV) | Município de Guimarães | 11/12/2026 | CC BY-NC 2.0 (http://creativecommons.org/licenses/by-nc/2.0/) |
| `cim-ave-rede-tp.zip` (`gtfs_ave_v9.13_20261103-2.zip`) | Rede de Transporte Público CIM do Ave (GTFS) | CIM do Ave / Ave Mobilidade | 11/12/2026 | CC BY (http://www.opendefinition.org/licenses/cc-by) |
| `cim-cavado-lote1.zip` (`gtfs_cav_9.4.2_20251120_l1.zip`) | Rede CIM do Cávado, Lote 1 (GTFS) | CIM do Cávado / Mov Cávado | 11/12/2026 | CC BY (http://www.opendefinition.org/licenses/cc-by) |
| `cim-cavado-lote2.zip` (`gtfs_cav_v9.4.1_20251120_l2.zip`) | Rede CIM do Cávado, Lote 2 (GTFS) | CIM do Cávado / Transdev & Avic Cávado | 11/12/2026 | CC BY (http://www.opendefinition.org/licenses/cc-by) |
| `barcelos-rede-tp.zip` (`11_gtfs_bcl_v4.4.1_20251120-tuba.zip`) | Rede de Transporte Público de Barcelos (GTFS) | Câmara Municipal de Barcelos / TUBA | 11/12/2026 | CC BY (http://www.opendefinition.org/licenses/cc-by) |
| `braga-estacionamento-bicicletas.geojson` (`suportes_estacion_bicicletas.geojson`) | Estacionamento de Braga: suportes de estacionamento de bicicletas (GeoJSON) | Câmara Municipal de Braga | 11/12/2026 | CC BY (http://www.opendefinition.org/licenses/cc-by) |
| `braga-tub.zip` (`tub_2026_1.zip`) | Rede de Transporte Público de Braga (GTFS) | Câmara Municipal de Braga / TUB | 11/12/2026 | CC BY (http://www.opendefinition.org/licenses/cc-by) |
| `famalicao-ciclovias.geojson` (`shapfileciclovias.geojson`) | Ciclovias de Vila Nova de Famalicão (GeoJSON) | Câmara Municipal de V. N. de Famalicão | 11/12/2026 | sem licença indicada no portal |

Os dados são dos seus publicadores e são aqui usados, com indicação da origem, num trabalho académico sem fins
comerciais (MEGSI, Universidade do Minho), como as licenças permitem. As ciclovias de Famalicão não têm licença no
portal: são usadas só para ilustrar a avaliação, por serem dados publicados no portal para reutilização.

Resultado esperado (regras por omissão, 11/12/2026): Guimabus **Bom, 100**; Contadores **Fraco, 68** (coluna
`cumulativeNumValue` repetida, S08; 13 colunas sem dados, S11); Ciclovias **Fraco, 68** (sem licença, F06); CIM do Ave **Fraco, 68** (9 troços a velocidade impossível, V07; 4674
paragens sem viagens, K09). O calendário da CIM do Ave também acaba a 31/12/2026. CIM do Cávado: os dois lotes
**Aceitável, 89** (paragens sem viagens, K09); calendário até 31/12/2026. Barcelos (TUBA): **Aceitável, 89** (K09); calendário até 31/12/2026. TUB de Braga: **Desatualizado, 35** (o calendário acabou a 12/10/2026, A01; também 2
troços a velocidade impossível, V07; 114 paragens sem viagens, K09; sem `feed_info.txt`, F03). Suportes de bicicletas de Braga: **Aceitável, 89**
(83 elementos sem identificador nem nome, G05; 5 identificadores repetidos, G08). O calendário da Guimabus vai até 31/12/2026: a
partir de 24/12 aparece o aviso de validade a expirar (A02, RN10) e depois de 31/12 o selo passa a Desatualizado
(A01, RN01).

**KML: não há ficheiro real.** O recurso KML dos pontos de carregamento elétrico de Braga não se conseguiu
descarregar do portal (11/12/2026). O único outro KML de Braga no portal, no dataset da Rede de Transporte Público
(`geoeub.kml`), não é uma rede de transportes: são 63 troços de ruas do centro de Braga, só com nome e traçado, sem
descrição (ver `docs/ALTERACOES_M3.md`, secção 5.7). Por isso, no grupo "Reais" do painel, o exemplo KML é o
ficheiro de demonstração `exemplos/kml/fraco-falhas-importantes.kml`, criado por nós e marcado como **não real**
(Fraco, 67: um posto em Lisboa, M06, e outro sem geometria, M03).
