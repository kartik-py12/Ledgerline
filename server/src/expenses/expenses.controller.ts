import { Body, Controller, Delete, Get, HttpCode, Param, ParseUUIDPipe, Patch, Post, Query } from '@nestjs/common';
import { ApiBearerAuth, ApiCreatedResponse, ApiNoContentResponse, ApiOkResponse, ApiTags } from '@nestjs/swagger';
import { AuthUser, CurrentUser } from '../common/auth.decorators';
import { ActivityService } from '../activity/activity.service';
import { AuditEntryView } from '../activity/activity.dto';
import {
  CommentView,
  CreateCommentDto,
  CreateExpenseDto,
  DeleteQuery,
  ExpenseView,
  ListExpensesQuery,
  UpdateExpenseDto,
} from './expenses.dto';
import { ExpensesService } from './expenses.service';

@ApiTags('expenses')
@ApiBearerAuth()
@Controller('groups/:groupId/expenses')
export class ExpensesController {
  constructor(
    private readonly expenses: ExpensesService,
    private readonly activity: ActivityService,
  ) {}

  @Post()
  @ApiCreatedResponse({ type: ExpenseView, description: 'Idempotent on the client-generated id.' })
  create(
    @CurrentUser() u: AuthUser,
    @Param('groupId', ParseUUIDPipe) groupId: string,
    @Body() dto: CreateExpenseDto,
  ): Promise<ExpenseView> {
    return this.expenses.create(u.userId, groupId, dto);
  }

  @Get()
  @ApiOkResponse({ type: [ExpenseView] })
  list(
    @CurrentUser() u: AuthUser,
    @Param('groupId', ParseUUIDPipe) groupId: string,
    @Query() q: ListExpensesQuery,
  ): Promise<ExpenseView[]> {
    return this.expenses.list(u.userId, groupId, q);
  }

  @Get(':expenseId')
  @ApiOkResponse({ type: ExpenseView })
  get(
    @CurrentUser() u: AuthUser,
    @Param('groupId', ParseUUIDPipe) groupId: string,
    @Param('expenseId', ParseUUIDPipe) expenseId: string,
  ): Promise<ExpenseView> {
    return this.expenses.get(u.userId, groupId, expenseId);
  }

  @Patch(':expenseId')
  @ApiOkResponse({ type: ExpenseView, description: 'Needs the current version; 409 version_conflict otherwise.' })
  update(
    @CurrentUser() u: AuthUser,
    @Param('groupId', ParseUUIDPipe) groupId: string,
    @Param('expenseId', ParseUUIDPipe) expenseId: string,
    @Body() dto: UpdateExpenseDto,
  ): Promise<ExpenseView> {
    return this.expenses.update(u.userId, groupId, expenseId, dto);
  }

  @Delete(':expenseId')
  @HttpCode(204)
  @ApiNoContentResponse({ description: 'Soft delete, idempotent; kept in the audit trail.' })
  remove(
    @CurrentUser() u: AuthUser,
    @Param('groupId', ParseUUIDPipe) groupId: string,
    @Param('expenseId', ParseUUIDPipe) expenseId: string,
    @Query() q: DeleteQuery,
  ): Promise<void> {
    return this.expenses.remove(u.userId, groupId, expenseId, q.version);
  }

  @Post(':expenseId/restore')
  @HttpCode(200)
  @ApiOkResponse({ type: ExpenseView })
  restore(
    @CurrentUser() u: AuthUser,
    @Param('groupId', ParseUUIDPipe) groupId: string,
    @Param('expenseId', ParseUUIDPipe) expenseId: string,
  ): Promise<ExpenseView> {
    return this.expenses.restore(u.userId, groupId, expenseId);
  }

  @Get(':expenseId/history')
  @ApiOkResponse({ type: [AuditEntryView], description: 'Every change to this expense, with before/after.' })
  async history(
    @CurrentUser() u: AuthUser,
    @Param('groupId', ParseUUIDPipe) groupId: string,
    @Param('expenseId', ParseUUIDPipe) expenseId: string,
  ): Promise<AuditEntryView[]> {
    await this.expenses.get(u.userId, groupId, expenseId, true);
    return this.activity.history('expense', expenseId);
  }

  @Post(':expenseId/comments')
  @ApiCreatedResponse({ type: CommentView })
  addComment(
    @CurrentUser() u: AuthUser,
    @Param('groupId', ParseUUIDPipe) groupId: string,
    @Param('expenseId', ParseUUIDPipe) expenseId: string,
    @Body() dto: CreateCommentDto,
  ): Promise<CommentView> {
    return this.expenses.addComment(u.userId, groupId, expenseId, dto);
  }

  @Get(':expenseId/comments')
  @ApiOkResponse({ type: [CommentView] })
  comments(
    @CurrentUser() u: AuthUser,
    @Param('groupId', ParseUUIDPipe) groupId: string,
    @Param('expenseId', ParseUUIDPipe) expenseId: string,
  ): Promise<CommentView[]> {
    return this.expenses.comments(u.userId, groupId, expenseId);
  }
}

