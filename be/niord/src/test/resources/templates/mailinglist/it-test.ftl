<#-- Test-only Freemarker template used by mailing-list execution integration tests. -->
IT-MAILINGLIST-TEMPLATE lang=${language} count=${messages?size}
<#list messages as m><#list m.references![] as r>reference=${r.messageId}
</#list></#list>