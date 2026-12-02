<script setup lang="ts">
import { nextTick } from "vue";
import { useRouter } from "vue-router";
import { useI18n } from "vue-i18n";
import { CheckCircle2, CircleHelp, TriangleAlert } from "lucide-vue-next";
import { Card, CardHeader, CardTitle, CardContent } from "@/components/ui/card";
import { Button } from "@/components/ui/button";
import { Table, TableBody, TableCell, TableRow } from "@/components/ui/table";
import { usePermissionHealth } from "@/composables/usePermissionHealth";
const { permissions, rows } = usePermissionHealth();
const { t } = useI18n();
const router = useRouter();
const isWindows = navigator.userAgent.includes("Windows");
async function act(row: typeof rows.value[number]) {
  if (row.action === "retry") void permissions.ensure(true);
  else if (row.action === "settings") {
    await router.push(row.destination!);
    await nextTick();
    const target = row.destination?.split("#")[1];
    if (target) document.getElementById(target)?.scrollIntoView({ block: "center" });
  }
  else void permissions.openSettings(row.destination as "accessibility" | "inputMonitoring" | "microphone");
}
</script>
<template>
  <Card id="permission-health">
    <CardHeader><CardTitle class="text-base">{{ t('permissionHealth.title') }}</CardTitle></CardHeader>
    <CardContent>
      <Table>
        <TableBody>
          <TableRow v-for="row in rows" :key="row.id">
            <TableCell><component :is="row.problem ? TriangleAlert : row.state === 'granted' ? CheckCircle2 : CircleHelp" class="size-4" :class="row.problem ? 'text-warning' : 'text-muted-foreground'" /><span class="sr-only">{{ t(`permissionHealth.states.${row.state}`) }}</span></TableCell>
            <TableCell><div class="font-medium">{{ t(`permissionHealth.names.${row.id}`) }}</div><p class="text-xs text-muted-foreground">{{ row.state === 'error' ? t('errors.keychainReadFailed') : row.problem ? t(row.id === 'microphone' && isWindows ? 'permissionHealth.windowsMicrophone' : `permissionHealth.impacts.${row.id}`) : t(`permissionHealth.states.${row.state}`) }}</p></TableCell>
            <TableCell><Button v-if="row.action" size="sm" variant="outline" :disabled="row.action === 'retry' && permissions.recovering" @click="act(row)">{{ t(`permissionHealth.actions.${row.action}`) }}</Button></TableCell>
          </TableRow>
        </TableBody>
      </Table>
      <p v-if="permissions.recoveryFailed" role="alert" class="text-sm text-destructive">{{ t('permissionHealth.restart') }}</p>
    </CardContent>
  </Card>
</template>
