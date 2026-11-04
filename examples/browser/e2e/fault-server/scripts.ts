export type Frame = string; // one "data: …\n\n" line
export type Script = { frames: (ordinal: number) => Frame[]; holdAfter?: (ordinal: number) => number | undefined };

const delta = (content: string) => `data: ${JSON.stringify({ choices: [{ index: 0, delta: { content } }] })}\n\n`;
const stop = `data: ${JSON.stringify({ choices: [{ index: 0, delta: {}, finish_reason: 'stop' }] })}\n\n`;
const done = 'data: [DONE]\n\n';
const toolCall = (args: object) =>
  `data: ${JSON.stringify({ choices: [{ index: 0, delta: { tool_calls: [{ index: 0, id: 'call_1', function: { name: 'save_plan', arguments: JSON.stringify(args) } }] } }] })}\n\n`;
const toolStop = `data: ${JSON.stringify({ choices: [{ index: 0, delta: {}, finish_reason: 'tool_calls' }] })}\n\n`;
const save = { planId: 'week-1', baseRevision: 0, servings: 2, recipeIds: ['veg-chickpea-curry'] };

export const scripts: Record<string, Script> = {
  text: { frames: () => [delta('Hello'), delta(' world'), stop, done] },
  streaming: { frames: () => [delta('first'), delta(' second'), stop, done], holdAfter: () => 1 },
  save: { frames: (n) => (n === 0 ? [toolCall(save), toolStop, done] : [delta('Saved.'), stop, done]) },
  'save-then-hang': { frames: (n) => (n === 0 ? [toolCall(save), toolStop, done] : [delta('…')]), holdAfter: (n) => (n >= 1 ? 1 : undefined) },
};
