<script setup lang="ts">
import { ref } from "vue";
import { useI18n } from "vue-i18n";
import { toast } from "vue-sonner";
import { BrushCleaning, LoaderCircle } from "lucide-vue-next";
import { useSettingsStore } from "@/stores/useSettingsStore";
import { useVocabularyCleanupStore } from "@/stores/useVocabularyCleanupStore";
import { Button } from "@/components/ui/button";
import { Checkbox } from "@/components/ui/checkbox";
import { Badge } from "@/components/ui/badge";
import { Dialog, DialogContent, DialogHeader, DialogTitle, DialogDescription, DialogFooter } from "@/components/ui/dialog";

const settings = useSettingsStore();
const store = useVocabularyCleanupStore();
const { t } = useI18n();
const open = ref(false);
async function show() {
  open.value = true;
  await store.prepare();
}
function changeOpen(value: boolean) {
  if (!store.busy) open.value = value;
}
function select(id: string, checked: boolean | "indeterminate") {
  store.selected = checked === true ? [...store.selected, id] : store.selected.filter((item) => item !== id);
}
async function remove() {
  const snapshots = await store.removeSelected();
  if (store.skippedCount) toast.warning(t("dictionary.cleanup.deleteSkipped", { count: store.skippedCount }));
  if (!snapshots.length) return;
  toast.success(t("dictionary.cleanup.deleted", { count: snapshots.length }), {
    action: { label: t("dictionary.inbox.undo"), onClick: async () => {
      const result = await store.restore(snapshots);
      if (result.skipped.length) toast.warning(t("dictionary.cleanup.skipped", { terms: result.skipped.join(t("dictionary.cleanup.termSeparator")) }));
      if (result.errors.length) toast.error(result.errors.join("\n"));
      if (!result.skipped.length && !result.errors.length) toast.success(t("dictionary.inbox.restored"));
    } },
  });
}
</script>

<template>
  <div>
    <Button variant="outline" size="sm" :disabled="!settings.hasLlmApiKey" @click="show">
      <BrushCleaning class="mr-1 h-4 w-4" />{{ t('dictionary.cleanup.title') }}
    </Button>
    <p v-if="!settings.hasLlmApiKey" class="mt-1 text-xs text-muted-foreground">{{ t('dictionary.cleanup.keyRequired') }}</p>
    <Dialog :open="open" @update:open="changeOpen">
      <DialogContent class="sm:max-w-2xl" :show-close-button="!store.busy" @escape-key-down="store.busy && $event.preventDefault()" @interact-outside="store.busy && $event.preventDefault()">
        <DialogHeader>
          <DialogTitle>{{ t('dictionary.cleanup.title') }}</DialogTitle>
          <DialogDescription>{{ t(store.started ? 'dictionary.cleanup.resultHint' : 'dictionary.cleanup.privacy') }}</DialogDescription>
        </DialogHeader>
        <p class="text-sm">{{ store.providerName }} · {{ store.model }}</p>
        <p class="text-sm">{{ t('dictionary.cleanup.calls', { count: store.callCount }) }}</p>
        <p v-if="store.error" role="alert" class="text-sm text-destructive">{{ store.error }}</p>
        <template v-if="!store.started">
          <p class="text-sm">{{ t('dictionary.cleanup.estimate', { count: store.sendTerms.length, calls: store.batches.length }) }}</p>
          <details class="max-h-64 overflow-auto text-sm">
            <summary class="cursor-pointer">{{ t('dictionary.cleanup.showTerms') }}</summary>
            <div class="mt-2 flex flex-wrap gap-2"><Badge v-for="term in store.sendTerms" :key="term" variant="secondary">{{ term }}</Badge></div>
          </details>
        </template>
        <div v-else class="max-h-[50vh] space-y-4 overflow-auto">
          <section v-for="group in ['extension', 'fragment'] as const" :key="group" class="rounded-lg border border-border">
            <h3 class="bg-muted/50 p-3 text-sm font-medium">{{ t(`dictionary.cleanup.${group}`) }} · {{ store[group].length }}</h3>
            <p v-if="group === 'fragment' && store.failed" role="alert" class="p-3 text-sm text-destructive">
              {{ t('dictionary.cleanup.incomplete') }}
              {{ store.batches.filter(batch => !batch.done).map(batch => batch.error).join(' / ') }}
              <Button size="sm" variant="outline" :disabled="store.busy" @click="store.run">{{ t('dictionary.cleanup.retry') }}</Button>
            </p>
            <p v-if="!store[group].length" class="p-3 text-sm text-muted-foreground">{{ t('dictionary.cleanup.empty') }}</p>
            <div v-for="entry in store[group]" :key="entry.id" class="flex items-center gap-3 border-t border-border p-3">
              <Checkbox :id="`cleanup-${entry.id}`" :disabled="store.busy" :model-value="store.selected.includes(entry.id)" @update:model-value="select(entry.id, $event)" />
              <label :for="`cleanup-${entry.id}`" class="min-w-0 flex-1 break-all text-sm">
                <span class="font-medium">{{ entry.term }}</span>
                <span class="block text-xs text-muted-foreground">{{ t(`dictionary.cleanup.${group}Reason`) }}</span>
              </label>
              <Badge variant="outline">{{ t('dictionary.weight') }} {{ entry.weight }}</Badge>
            </div>
          </section>
        </div>
        <p v-if="store.busy" role="status" class="flex items-center gap-2 text-sm text-muted-foreground"><LoaderCircle class="h-4 w-4 animate-spin" />{{ t('dictionary.cleanup.checking') }}</p>
        <DialogFooter>
          <Button variant="outline" :disabled="store.busy" @click="changeOpen(false)">{{ t('dictionary.cleanup.close') }}</Button>
          <Button v-if="!store.started" :disabled="store.busy || !!store.error || !settings.hasLlmApiKey" @click="store.run">{{ t('dictionary.cleanup.start') }}</Button>
          <Button v-else variant="destructive" :disabled="store.busy || !store.selected.length" @click="remove">{{ t('dictionary.cleanup.deleteSelected', { count: store.selected.length }) }}</Button>
        </DialogFooter>
      </DialogContent>
    </Dialog>
  </div>
</template>
