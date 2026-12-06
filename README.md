# TunnelBridge — servidor de licenças (Pix + cartão/cripto exterior)

Recebe o pedido de compra do app, gera a cobrança (Pix no Brasil via PixGo, cartão via
Onramp Pay/MoonPay no exterior), e assim que o pagamento é confirmado — pelo webhook,
sem ninguém revisar — já gera e devolve a licença pronta para o app ativar. Zero
dependências de npm: só os módulos nativos do Node (`http`, `crypto`, `fs`).

## O que já funciona, testado
- `license.js` gera o código `TBL2...` **no formato exato** que o app já sabe conferir
  (mesmo payload de 16 bytes, mesma assinatura ECDSA P-256) — testado de ponta a ponta
  contra o `LicenseCore.java` real do app (uma chave de teste, não a de produção): o
  código gerado aqui foi conferido com sucesso pelo verificador do app sem nenhuma
  mudança nele.
- Fluxo completo de pedido → cobrança → webhook → licença → consulta de status.
- Sem banco de dados: os pedidos ficam em `data/orders.json` (criado sozinho).

## O que falta ajustar (meu melhor palpite, não documentação oficial)
Não encontrei documentação pública da "PixGo" nem da "Onramp Pay" com esses nomes —
os arquivos `providers/pixgo.js` e `providers/onramp.js` foram escritos a partir do que
foi descrito (valor + id do pedido + carteira Liquid → copia-e-cola + QR; criar carteira
com destino + webhook → endereço temporário + token → link de checkout MoonPay). Tudo
marcado com `// AJUSTAR` é o que precisa ser corrigido com a documentação real:
- o caminho exato de cada endpoint;
- os nomes dos campos do corpo da requisição e da resposta;
- o cabeçalho e o esquema de assinatura de cada webhook (assumi HMAC-SHA256 num
  cabeçalho `X-PixGo-Signature` / `X-Onramp-Signature` — provavelmente precisa trocar).

Só esses dois arquivos. O resto (pedidos, licença, servidor HTTP) não muda.

## Configurar
```
cp .env.example .env
# preencher CREATOR_PASSWORD (a mesma senha do gerador de licença do app) e as
# credenciais da PixGo/Onramp Pay — nunca commitar o .env
npm start
```

## Rotas
- `POST /orders` — `{ deviceId, region: "br"|"intl", email? }` → cria o pedido e a
  cobrança; devolve `{ orderId, pix: {...} }` (BR) ou `{ orderId, checkoutUrl }` (exterior).
- `GET /orders/:id` — `{ status, licenseCode }`; o app fica chamando esta rota a cada
  poucos segundos até `status === "paid"` e pega o código na hora.
- `POST /webhooks/pixgo` / `POST /webhooks/onramp` — chamadas pelos provedores.
- `POST /test/pay` — **só existe com `TEST_MODE=true`**. Recebe `{ orderId }` e marca o
  pedido como pago na hora, pulando PixGo/Onramp Pay — gera uma licença REAL e válida
  (assinada com a `CREATOR_PASSWORD` de verdade). Serve pra testar o app inteiro (compra →
  ativação → contagem dos dias) sem precisar das credenciais dos provedores ainda. **Nunca
  deixar `TEST_MODE=true` depois que o app for vendido de verdade** — qualquer um que
  souber a URL poderia gerar licença de graça.

## Implantar na mesma Hostinger do drdetector.com.br
Rodar como um app Node.js dentro do mesmo plano, com as variáveis de ambiente acima
configuradas no painel (nunca no código) e o domínio/subdomínio apontando pra cá, para
que o `PUBLIC_BASE_URL` e a URL dos webhooks fiquem acessíveis pela internet.
